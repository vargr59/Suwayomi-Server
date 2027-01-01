/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

/*
 * Adds PDF entries to the official WebUI:
 * - "Save as PDF" in the menu of a chapter, saves the PDF on this device
 * - "Create PDFs of selected" in the menu of selected chapters, creates the missing PDFs on the server
 * - "PDF" and "Check" below "Downloads" in the navigation, show the queues of the PDF creations and of the checks, with which the
 *   server fetches missing pages of downloaded chapters on its own
 * - a switch below "Save as CBZ archive" in the download settings
 * - the error of a failed download in the download queue opens a dialog with its message
 * It also removes the thin lines between the pages of the reader and hides the page counter overlay.
 * When the library search shows no results, it queries the server with case-insensitive matching.
 * The entries for PDFs are missing if the server has them disabled.
 * If the WebUI changes and an entry finds no place anymore, it is missing and everything else keeps working.
 */
(() => {
    const TEXTS = {
        en: {
            save: 'Save as PDF',
            saveSelected: 'Create PDFs of selected',
            creating: 'Creating PDFs',
            created: (count) => `${count} PDFs are ready`,
            repaired: (count) => `${count} of them repaired`,
            createFailed: (count) => `${count} failed`,
            checking: 'Checking',
            checked: (count) => `${count} chapters are complete`,
            nothingToCheck: 'No downloaded chapters',
            queued: (count) => (count > 1 ? `Added ${count} series to the queue` : 'Added to the queue'),
            checkTab: 'Check',
            pdfTab: 'PDF creation',
            remaining: (count) => `${count} remaining`,
            back: 'Back',
            empty: 'The queue is empty',
            emptyHint: 'Downloaded chapters get checked automatically. The ones with missing pages show up here and get repaired.',
            pdfEmptyHint: 'Open a series, select downloaded chapters and press "Create PDFs of selected" in their menu.',
            clearFinished: 'Clear finished',
            pause: 'Pause',
            resume: 'Resume',
            paused: 'Paused',
            pausing: 'Pauses after this chapter',
            waiting: 'Waiting',
            finished: 'Finished',
            stopping: 'Stops after this chapter',
            page: (page, count) => `fetching page ${page} / ${count}`,
            repairedChapters: 'Repaired',
            failedChapters: 'Failed',
            missingPages: (pages) => `missing pages ${pages}`,
            remove: 'Remove',
            retry: 'Check again',
            checkFailed: 'Failed to check the chapters',
            setting: 'Save downloaded chapters as PDF',
            preparing: 'Preparing the PDF…',
            done: 'PDF saved',
            failed: 'Failed to create the PDF',
            settingFailed: 'Failed to save changes',
            downloadError: 'Download error',
            showDownloadError: 'Show the error',
            attempts: (count) => `Attempts: ${count}`,
            noDownloadError: 'The server has no error message for this download anymore.',
            copy: 'Copy',
            copied: 'Copied',
            close: 'Close',
        },
        fr: {
            save: 'Enregistrer en PDF',
            saveSelected: 'Créer les PDF de la sélection',
            creating: 'Création des PDF',
            created: (count) => `${count} PDF prêts`,
            repaired: (count) => `dont ${count} réparé${count > 1 ? 's' : ''}`,
            createFailed: (count) => `${count} en échec`,
            checking: 'Vérification',
            checked: (count) => `${count} chapitres complets`,
            nothingToCheck: 'Aucun chapitre téléchargé',
            queued: (count) => (count > 1 ? `${count} séries ajoutées à la file` : 'Ajouté à la file'),
            checkTab: 'Vérification',
            pdfTab: 'Création PDF',
            remaining: (count) => `${count} restants`,
            back: 'Retour',
            empty: 'La file est vide',
            emptyHint:
                'Les chapitres téléchargés sont vérifiés automatiquement. Ceux avec des pages manquantes apparaissent ici et sont réparés.',
            pdfEmptyHint:
                'Ouvre une série, sélectionne des chapitres téléchargés et choisis « Créer les PDF de la sélection » dans leur menu.',
            clearFinished: 'Effacer les terminées',
            pause: 'Suspendre',
            resume: 'Reprendre',
            paused: 'En pause',
            pausing: 'Pause après ce chapitre',
            waiting: 'En attente',
            finished: 'Terminé',
            stopping: "S'arrête après ce chapitre",
            page: (page, count) => `récupère la page ${page} / ${count}`,
            repairedChapters: 'Réparés',
            failedChapters: 'En échec',
            missingPages: (pages) => `pages manquantes : ${pages}`,
            remove: 'Retirer',
            retry: 'Revérifier',
            checkFailed: 'Impossible de vérifier les chapitres',
            setting: 'Enregistrer les chapitres téléchargés en PDF',
            preparing: 'Préparation du PDF…',
            done: 'PDF enregistré',
            failed: 'Impossible de créer le PDF',
            settingFailed: "Échec de l'enregistrement des modifications",
            downloadError: 'Erreur de téléchargement',
            showDownloadError: "Afficher l'erreur",
            attempts: (count) => `Tentatives : ${count}`,
            noDownloadError: "Le serveur n'a plus de message d'erreur pour ce téléchargement.",
            copy: 'Copier',
            copied: 'Copié',
            close: 'Fermer',
        },
    };
    const PDF_ICON =
        'M20 2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2m-8.5 7.5c0 .83-.67 1.5-1.5 1.5H9v2H7.5V7H10c.83 0 1.5.67 1.5 1.5zm5 2c0 .83-.67 1.5-1.5 1.5h-2.5V7H15c.83 0 1.5.67 1.5 1.5zm4-3H19v1h1.5V11H19v2h-1.5V7h3zM9 9.5h1v-1H9zM4 6H2v14c0 1.1.9 2 2 2h14v-2H4zm10 5.5h1v-3h-1z';
    const CHECK_ICON =
        'M20 3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2M10 17H5v-2h5zm0-4H5v-2h5zm0-4H5V7h5zm4.82 6L12 12.16l1.41-1.41 1.41 1.42L17.99 9l1.42 1.42z';
    const setIcon = (element, path) => {
        element.querySelector('svg').innerHTML = `<path fill-rule="evenodd" d="${path}"></path>`;
    };

    let texts = TEXTS[navigator.language.slice(0, 2)] ?? TEXTS.en;

    // With the login of the WebUI, its token is only known to its own requests
    let authorization = null;
    const originalFetch = window.fetch;
    window.fetch = function fetch(input, init) {
        try {
            const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
            const value = headers.get('Authorization');
            if (value?.startsWith('Bearer ')) {
                authorization = value;
            }
        } catch {
            // never get in the way of the WebUI
        }
        return originalFetch.apply(this, arguments);
    };

    const request = async (path, options = {}) => {
        const response = await originalFetch.call(window, new URL(`api/${path}`, document.baseURI), {
            ...options,
            headers: { ...options.headers, ...(authorization && { Authorization: authorization }) },
        });
        if (!response.ok) {
            throw new Error(`HTTP ${response.status}`);
        }
        return response;
    };

    const graphql = async (query, variables) => {
        const response = await request('graphql', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ query, variables }),
        });
        const { data, errors } = await response.json();
        if (errors?.length) {
            throw new Error(errors[0].message);
        }
        return data;
    };

    let toast;
    let toastTimeout;
    let isJobToast = false;
    /** The tab that a click on the toast opens */
    let toastTab;
    let isProgressHidden = false;
    const showToast = (message, duration, isJob = false) => {
        isJobToast = isJob;
        if (!toast) {
            toast = document.createElement('div');
            toast.setAttribute('role', 'status');
            toast.style.cssText =
                'position:fixed;left:50%;bottom:88px;transform:translateX(-50%);z-index:2000;padding:12px 20px;' +
                'border-radius:12px;background:#16161f;color:#fff;border:1px solid rgba(255,255,255,.1);' +
                'box-shadow:0 12px 32px rgba(0,0,0,.5);font:500 14px/1.4 inherit;width:max-content;max-width:80vw;white-space:pre-line';
            // The progress can take long, a click hides it until the result is known and shows the queue instead
            toast.addEventListener('click', () => {
                toast.hidden = true;
                if (isJobToast) {
                    isProgressHidden = true;
                    openPanel(toastTab);
                }
            });
            document.body.append(toast);
        }
        clearTimeout(toastTimeout);
        toast.textContent = message;
        toast.style.fontFamily = getComputedStyle(document.body).fontFamily;
        toast.hidden = false;
        if (duration) {
            toastTimeout = setTimeout(() => {
                toast.hidden = true;
            }, duration);
        }
    };

    const pending = new Set();
    const savePdf = async ({ mangaId, chapterIndex }) => {
        const path = `v1/manga/${mangaId}/chapter/${chapterIndex}/pdf`;
        if (pending.has(path)) {
            return;
        }

        pending.add(path);
        showToast(texts.preparing);
        try {
            const response = await request(path);
            const [, fileName] = /filename\*=UTF-8''([^;]+)/.exec(response.headers.get('Content-Disposition')) ?? [];
            const url = URL.createObjectURL(await response.blob());
            const link = document.createElement('a');
            link.href = url;
            link.download = fileName ? decodeURIComponent(fileName) : 'chapter.pdf';
            link.click();
            setTimeout(() => URL.revokeObjectURL(url), 60_000);
            showToast(texts.done, 3000);
        } catch (e) {
            showToast(`${texts.failed} (${e.message})`, 6000);
        } finally {
            pending.delete(path);
        }
    };

    const setText = (element, text) => {
        if (element.textContent !== text) {
            element.textContent = text;
        }
    };
    const sleep = (ms) =>
        new Promise((resolve) => {
            setTimeout(resolve, ms);
        });

    /** The checks and PDF creations of the server, one per manga */
    let jobs = [];
    /** The checks and the PDF creations have their own queue and tab, "getTexts" as the language gets loaded later */
    const CHECK_TAB = {
        hash: '#check',
        icon: CHECK_ICON,
        isRepair: true,
        isPaused: false,
        getTexts: () => ({ title: texts.checkTab, hint: texts.emptyHint, running: texts.checking, result: texts.checked }),
    };
    const PDF_TAB = {
        hash: '#pdf',
        icon: PDF_ICON,
        isRepair: false,
        isPaused: false,
        getTexts: () => ({ title: texts.pdfTab, hint: texts.pdfEmptyHint, running: texts.creating, result: texts.created }),
    };
    /** The server can have PDFs disabled, they are not offered until this is known */
    let isPdfEnabled = false;
    const getTabs = () => (isPdfEnabled ? [PDF_TAB, CHECK_TAB] : [CHECK_TAB]);
    const getTab = ({ isRepair }) => (isRepair ? CHECK_TAB : PDF_TAB);
    const getTabJobs = (tab) => jobs.filter(({ isRepair }) => isRepair === tab.isRepair);
    /** The jobs of this page, their progress and result are shown in the toast */
    const trackedJobIds = new Set();
    let toastPausedUntil = 0;
    const isActive = ({ done, total }) => done < total;
    const sum = (list, getValue) => list.reduce((result, item) => result + getValue(item), 0);
    const listNames = (names) => names.slice(0, 10).join(', ') + (names.length > 10 ? '…' : '');

    const getProgressText = (trackedJobs, job) => {
        const name = [job.title, job.current?.name].filter(Boolean).join(' – ');
        const count = `${sum(trackedJobs, ({ done }) => done)} / ${sum(trackedJobs, ({ total }) => total)}`;
        return `${getTab(job).getTexts().running} : ${name} (${count})`;
    };

    const getResultText = (trackedJobs) => {
        const failed = trackedJobs.flatMap((job) => job.failed);
        const repairedCount = sum(trackedJobs, ({ repaired }) => repaired.length);
        const count = sum(trackedJobs, ({ done }) => done) - failed.length;
        const result = [getTab(trackedJobs[0]).getTexts().result(count)];
        if (repairedCount) {
            result.push(texts.repaired(repairedCount));
        }
        if (failed.length) {
            result.push(`${texts.createFailed(failed.length)} (${listNames(failed.map(({ name }) => name))})`);
        }
        return result.join(', ');
    };

    const updateJobToast = () => {
        if (!trackedJobIds.size || Date.now() < toastPausedUntil) {
            return;
        }

        const progress = [];
        getTabs().forEach((tab) => {
            const trackedJobs = getTabJobs(tab).filter(({ id, isStopping }) => trackedJobIds.has(id) && !isStopping);
            const job = trackedJobs.find(({ current }) => current) ?? trackedJobs.find(isActive);
            if (job) {
                if (job.current || !tab.isPaused) {
                    progress.push(getProgressText(trackedJobs, job));
                    toastTab = tab;
                }
                return;
            }

            trackedJobs.forEach(({ id }) => trackedJobIds.delete(id));
            if (trackedJobs.length && !getOpenTab()) {
                const duration = trackedJobs.some(({ failed }) => failed.length) ? 60_000 : 6000;
                toastTab = tab;
                showToast(getResultText(trackedJobs), duration, true);
                // the progress of the other tab comes back afterwards
                toastPausedUntil = Date.now() + 6000;
            }
        });
        // removed jobs
        [...trackedJobIds].filter((id) => !jobs.some((job) => job.id === id)).forEach((id) => trackedJobIds.delete(id));

        if (Date.now() < toastPausedUntil) {
            return;
        }
        if (progress.length && !getOpenTab()) {
            if (!isProgressHidden) {
                showToast(progress.join('\n'), undefined, true);
            }
        } else if (toast && isJobToast) {
            toast.hidden = true;
        }
    };

    const setState = (state) => {
        jobs = state.jobs;
        isPdfEnabled = state.isPdfEnabled;
        CHECK_TAB.isPaused = state.isRepairPaused;
        PDF_TAB.isPaused = state.isPdfPaused;
        updateJobToast();
        updateNavigation();
        updatePanel();
    };

    let isPolling = false;
    const pollJobs = async () => {
        if (isPolling) {
            return;
        }

        isPolling = true;
        try {
            do {
                let delay = 1000;
                try {
                    setState(await (await request('v1/check')).json());
                } catch {
                    // the server can be restarting
                    delay = 5000;
                }
                await sleep(delay);
            } while (jobs.some(isActive) || getOpenTab());
        } finally {
            isPolling = false;
        }
    };

    const addJobs = async (path, parameters, failedText) => {
        try {
            const response = await request(path, { method: 'POST', body: new URLSearchParams(parameters) });
            const newJobs = await response.json();
            if (!newJobs.length) {
                showToast(texts.nothingToCheck, 3000);
                return;
            }

            newJobs.forEach(({ id }) => trackedJobIds.add(id));
            isProgressHidden = false;
            toastTab = getTab(newJobs[0]);
            const { isPaused } = toastTab;
            if (!getOpenTab() && (newJobs.length > 1 || isPaused || getTabJobs(toastTab).some(isActive))) {
                const queued = texts.queued(newJobs.length);
                showToast(isPaused ? `${queued} (${texts.paused})` : queued, 4000, true);
                toastPausedUntil = Date.now() + 2000;
            }
            pollJobs();
        } catch (e) {
            showToast(`${failedText} (${e.message})`, 6000);
        }
    };
    const createPdfs = (chapters) =>
        addJobs('v1/chapter/pdf', { chapterIds: chapters.map(({ id }) => id).join(',') }, texts.failed);
    const checkMangas = (mangaIds) => addJobs('v1/check', { mangaIds: mangaIds.join(',') }, texts.checkFailed);

    const changeQueue = async (paths, method) => {
        try {
            for (const path of paths) {
                setState(await (await request(`v1/check/${path}`, { method })).json());
            }
        } catch (e) {
            showToast(`${texts.checkFailed} (${e.message})`, 6000);
        }
    };

    const removeJobs = (jobIds) => changeQueue(jobIds, 'DELETE');
    const togglePause = ({ isPaused, isRepair }) => changeQueue([`${isPaused ? 'resume' : 'pause'}/${isRepair}`], 'POST');

    // The page can be reloaded while the server is still busy
    const resumeProgress = async () => {
        for (let isLoaded = false; !isLoaded; ) {
            try {
                setState(await (await request('v1/check')).json());
                isLoaded = true;
            } catch {
                // the user is not logged in yet, or the server is starting
                await sleep(3000);
            }
        }
        update();
        // the ones that the server added on its own only show up in the navigation
        jobs.filter((job) => isActive(job) && !job.isAutomatic).forEach(({ id }) => trackedJobIds.add(id));
        if (jobs.some(isActive)) {
            pollJobs();
        }
    };


    /*
     * The router of the WebUI only knows its own pages, so a queue is a panel above the current page.
     * It is open while the URL has its hash: "back" closes it, and so does every navigation of the WebUI.
     */
    const getOpenTab = () => getTabs().find(({ hash }) => window.location.hash === hash);
    const getUrl = (hash) => `${window.location.pathname}${window.location.search}${hash}`;
    const openPanel = (tab) => {
        const openTab = getOpenTab();
        if (!openTab) {
            window.history.pushState({ ...window.history.state, isCheckPanel: true }, '', getUrl(tab.hash));
        } else if (openTab !== tab) {
            window.history.replaceState(window.history.state, '', getUrl(tab.hash));
        }
        updateJobToast();
        updateNavigation();
        updatePanel();
    };
    const closePanel = () => {
        if (window.history.state?.isCheckPanel) {
            window.history.back();
            return;
        }
        window.history.replaceState(window.history.state, '', getUrl(''));
        updateNavigation();
        updatePanel();
    };

    const PANEL_STYLE = `
        #check-panel { position: fixed; inset: 0; z-index: 1250; overflow: auto; overscroll-behavior: contain; color: inherit }
        #check-panel[hidden] { display: none }
        #check-panel header { position: sticky; top: 0; z-index: 1; display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px;
            min-height: 64px; padding: calc(env(safe-area-inset-top) + 8px) 16px 8px; background: inherit; border-bottom: 1px solid rgba(128, 128, 128, .2) }
        #check-panel h1 { flex: 1 1 200px; margin: 0; font-size: 1.5rem; font-weight: 700 }
        #check-panel main { max-width: 900px; padding: 16px; display: grid; gap: 12px }
        #check-panel button { font: inherit; font-size: .875rem; font-weight: 600; color: inherit; cursor: pointer; padding: 8px 14px;
            border-radius: 10px; border: 1px solid rgba(128, 128, 128, .4); background: none; white-space: nowrap }
        #check-panel button:hover { background: rgba(128, 128, 128, .15) }
        #check-panel button[hidden] { display: none }
        #check-panel .check-back { border: 0; padding: 8px; border-radius: 50%; line-height: 0 }
        #check-panel .check-back svg { width: 24px; height: 24px; fill: currentColor }
        #check-panel .check-empty { padding: 48px 16px; text-align: center }
        #check-panel article { padding: 16px; border-radius: 14px; background: rgba(128, 128, 128, .12); min-width: 0 }
        #check-panel article > div:first-child { display: flex; flex-wrap: wrap; align-items: center; gap: 8px }
        #check-panel article a { flex: 1 1 160px; color: inherit; text-decoration: none; font-weight: 700; font-size: 1.05rem;
            overflow-wrap: anywhere }
        #check-panel progress { width: 100%; height: 6px; margin: 12px 0 8px; display: block; appearance: none; border: 0;
            border-radius: 3px; overflow: hidden; background: rgba(128, 128, 128, .25) }
        #check-panel progress::-webkit-progress-bar { background: rgba(128, 128, 128, .25) }
        #check-panel progress::-webkit-progress-value { background: var(--check-accent) }
        #check-panel progress::-moz-progress-bar { background: var(--check-accent) }
        #check-panel p { margin: 4px 0 0; font-size: .875rem; overflow-wrap: anywhere }
        #check-panel p:empty { display: none }
        #check-panel .check-muted { opacity: .7 }
        #check-panel .check-failed { color: #f87171 }
        a[data-check-nav][aria-current] { background: rgba(128, 128, 128, .2) }
        body:has(#check-panel:not([hidden])) .MuiDrawer-root a.Mui-selected { background: none; box-shadow: none }
        body:has(#check-panel:not([hidden])) .MuiDrawer-root a.Mui-selected :is(svg, p) { color: inherit }
    `;
    const BACK_ICON = 'M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20z';

    const create = (tag, { className = '', text = '', onClick } = {}, children = []) => {
        const element = document.createElement(tag);
        element.className = className;
        element.textContent = text;
        element.append(...children);
        if (onClick) {
            element.addEventListener('click', onClick);
        }
        return element;
    };

    let panel;
    const createPanel = () => {
        const back = create('button', { className: 'check-back', onClick: closePanel });
        back.innerHTML = `<svg viewBox="0 0 24 24"><path d="${BACK_ICON}"></path></svg>`;
        const title = create('h1');
        const clear = create('button', {
            onClick: () => removeJobs(getTabJobs(getOpenTab()).filter((job) => !isActive(job)).map(({ id }) => id)),
        });
        const pause = create('button', { onClick: () => togglePause(getOpenTab()) });
        const list = create('main');
        const element = create('section', {}, [create('header', {}, [back, title, clear, pause]), list]);
        element.id = 'check-panel';
        document.head.append(create('style', { text: PANEL_STYLE }));
        document.body.append(element);
        return { element, back, title, clear, pause, list, empty: create('div', { className: 'check-empty' }), rows: new Map() };
    };

    // The rows stay the same elements, otherwise an update could swallow a click
    const createRow = ({ id, mangaId, title }) => {
        const link = create('a', { text: title });
        link.href = new URL(`manga/${mangaId}`, document.baseURI);
        const retry = create('button', { text: texts.retry, onClick: () => checkMangas([mangaId]) });
        const remove = create('button', { text: texts.remove, onClick: () => removeJobs([id]) });
        const progress = create('progress');
        const status = create('p');
        const repaired = create('p', { className: 'check-muted' });
        const failed = create('div');
        const element = create('article', {}, [
            create('div', {}, [link, retry, remove]),
            progress,
            status,
            repaired,
            failed,
        ]);
        return { element, retry, remove, progress, status, repaired, failed };
    };

    const getStatusText = (job) => {
        const count = `${job.done} / ${job.total}`;
        const { isPaused } = getTab(job);
        if (!isActive(job)) {
            return [texts.finished, count].join(' · ');
        }
        if (!job.current) {
            return [isPaused ? texts.paused : texts.waiting, count].join(' · ');
        }
        const { name, page, pageCount } = job.current;
        return [count, name, page && texts.page(page, pageCount), job.isStopping ? texts.stopping : isPaused && texts.pausing]
            .filter(Boolean)
            .join(' · ');
    };

    const getFailedText = ({ name, error }) => {
        const [, pages, reason] = /^Pages \[([^\]]+)\] of \d+ are missing: (.*)$/s.exec(error) ?? [];
        return `${name} – ${pages ? `${texts.missingPages(pages)} (${reason})` : error}`;
    };

    const updateRow = (row, job) => {
        row.progress.max = job.total;
        row.progress.value = job.done;
        row.retry.hidden = isActive(job) || !job.isRepair || !job.failed.length;
        row.remove.hidden = job.isStopping;
        setText(row.status, getStatusText(job));
        setText(row.repaired, job.repaired.length ? `${texts.repairedChapters} : ${job.repaired.join(', ')}` : '');
        if (row.failed.childElementCount !== job.failed.length) {
            row.failed.replaceChildren(
                ...job.failed.map((chapter) =>
                    create('p', { className: 'check-failed', text: `${texts.failedChapters} : ${getFailedText(chapter)}` }),
                ),
            );
        }
    };

    const updatePanel = () => {
        const tab = getOpenTab();
        if (!tab) {
            if (panel) {
                panel.element.hidden = true;
            }
            return;
        }

        panel ??= createPanel();
        const { element, back, title, clear, pause, list, empty, rows } = panel;
        if (element.hidden || !element.dataset.isShown) {
            element.dataset.isShown = '';
            element.hidden = false;
        }
        // same look as the page below
        const { backgroundColor, fontFamily, color } = getComputedStyle(document.body);
        const accent = document.querySelector('.MuiFab-primary, .MuiButton-contained, .MuiBadge-colorPrimary');
        Object.assign(element.style, {
            backgroundColor,
            fontFamily,
            color,
            left: `${document.querySelector('.MuiDrawer-paper')?.getBoundingClientRect().right ?? 0}px`,
        });
        element.style.setProperty('--check-accent', accent ? getComputedStyle(accent).backgroundColor : '#a78bfa');
        back.setAttribute('aria-label', texts.back);
        const tabTexts = tab.getTexts();
        const tabJobs = getTabJobs(tab);
        element.setAttribute('aria-label', tabTexts.title);
        setText(title, tabTexts.title);
        setText(clear, texts.clearFinished);
        clear.hidden = tabJobs.every(isActive);
        setText(pause, tab.isPaused ? texts.resume : texts.pause);
        pause.hidden = !tab.isPaused && !tabJobs.some(isActive);

        const getRank = (job) => (job.current ? 0 : isActive(job) ? 1 : 2);
        const sortedJobs = tabJobs.toSorted((a, b) => getRank(a) - getRank(b));
        const elements = sortedJobs.map((job) => {
            const row = rows.get(job.id) ?? createRow(job);
            rows.set(job.id, row);
            updateRow(row, job);
            return row.element;
        });
        [...rows.keys()].filter((id) => !jobs.some((job) => job.id === id)).forEach((id) => rows.delete(id));
        if (!elements.length) {
            if (!empty.childElementCount) {
                empty.append(create('strong'), create('p', { className: 'check-muted' }));
            }
            setText(empty.firstChild, texts.empty);
            setText(empty.lastChild, tabTexts.hint);
            elements.push(empty);
        }
        if (elements.length !== list.children.length || elements.some((item, index) => item !== list.children[index])) {
            list.replaceChildren(...elements);
        }
        pollJobs();
    };

    const updateNavigationItem = (tab, previous, template, look) => {
        const next = previous.nextElementSibling;
        let item = next?.dataset.checkNav === tab.hash ? next : null;
        if (item?.dataset.look !== look) {
            item?.remove();
            item = template.cloneNode(true);
            item.dataset.checkNav = tab.hash;
            item.dataset.look = look;
            item.classList.remove('Mui-focusVisible');
            item.querySelectorAll('.MuiTouchRipple-root').forEach((element) => element.remove());
            setIcon(item, tab.icon);
            item.addEventListener('click', (event) => {
                event.preventDefault();
                openPanel(tab);
            });
            previous.after(item);
        }

        const url = getUrl(tab.hash);
        if (item.getAttribute('href') !== url) {
            item.setAttribute('href', url);
        }
        setText(
            item.querySelector('.MuiListItemText-primary p') ?? item.querySelector('.MuiListItemText-primary'),
            tab.getTexts().title,
        );
        const count = sum(getTabJobs(tab), ({ done, total }) => total - done);
        const secondary = item.querySelector('.MuiListItemText-secondary, .MuiListItemText-root > .MuiTypography-caption');
        if (secondary) {
            const row = item.querySelector('li');
            const isCollapsed = !!row && getComputedStyle(row).flexDirection === 'column';
            const state = [tab.isPaused && texts.paused, texts.remaining(count)].filter(Boolean).join(' – ');
            setText(secondary, count && !isCollapsed ? state : '');
        }
        const badge = item.querySelector('.MuiBadge-badge');
        if (badge) {
            setText(badge, count ? `${count > 99 ? '99+' : count}` : '');
            badge.style.transform = count ? 'scale(1) translate(50%, -50%)' : '';
        }
        item.toggleAttribute('aria-current', getOpenTab() === tab);
        return item;
    };

    // "Downloads" is in the sidebar, and on small screens on the page "More"
    const DOWNLOADS_LINK = '#root a[href$="/downloads"]:not([href*="/settings/"])';
    const updateNavigation = () => {
        document.querySelectorAll(DOWNLOADS_LINK).forEach((downloads) => {
            const isSidebar = !!downloads.closest('.MuiDrawer-root');
            // an entry without badge that is not the current page
            const template = isSidebar
                ? [...downloads.parentElement.querySelectorAll('a[href$="/settings"], a[href$="/about"]')].find(
                      (link) => !window.location.pathname.startsWith(new URL(link.href).pathname),
                  )
                : downloads;
            if (!template) {
                return;
            }

            // the sidebar can be collapsed
            const look = [template, ...template.querySelectorAll('*')].map((element) => element.getAttribute('class')).join();
            let previous = downloads;
            getTabs().forEach((tab) => {
                previous = updateNavigationItem(tab, previous, template, look);
            });
        });
    };

    // Only the visible chapters are on the page, the whole selection is only known to the React component of the menu
    const getSelectedChapters = (element) => {
        const fiberKey = Object.keys(element).find((key) => key.startsWith('__reactFiber$'));
        for (let fiber = element[fiberKey]; fiber; fiber = fiber.return) {
            const selectedChapters = fiber.memoizedProps?.selectedChapters;
            if (Array.isArray(selectedChapters)) {
                return selectedChapters;
            }
        }
        return [];
    };

    // The menu does not know its chapter, it is the one that was pressed last
    let pressedChapter = null;
    const rememberChapter = ({ target }) => {
        const href = target.closest?.('a[href*="/chapter/"]')?.getAttribute('href');
        const [, mangaId, chapterIndex] = /\/manga\/(\d+)\/chapter\/(\d+)/.exec(href) ?? [];
        pressedChapter = mangaId ? { mangaId, chapterIndex } : null;
    };
    ['pointerdown', 'keydown', 'contextmenu'].forEach((type) => document.addEventListener(type, rememberChapter, true));

    const appendMenuItem = (menu, template, { icon, text, isDisabled = false, onClick }) => {
        const item = template.cloneNode(true);
        item.dataset.pdf = '';
        item.tabIndex = -1;
        item.classList.remove('Mui-focusVisible');
        item.classList.toggle('Mui-disabled', isDisabled);
        item.setAttribute('aria-disabled', isDisabled);
        setIcon(item, icon);
        item.querySelector('.MuiListItemText-root .MuiTypography-root').textContent = text;
        item.addEventListener('click', () => {
            menu.closest('.MuiModal-root')?.querySelector('.MuiBackdrop-root')?.click();
            onClick();
        });
        menu.append(item);
    };

    const addMenuItem = (menu) => {
        // not the first ones, these can have a submenu
        const template = [...menu.querySelectorAll('li[role="menuitem"]')].at(-1);
        if (!template || menu.querySelector('[data-pdf]')) {
            return;
        }

        if (!isPdfEnabled) {
            return;
        }

        const chapter = pressedChapter;
        const selectedChapters = chapter ? [] : getSelectedChapters(template);
        if (!chapter && !selectedChapters.length) {
            return;
        }

        const downloadedChapters = selectedChapters.filter(({ isDownloaded }) => isDownloaded);
        const selectedCount = downloadedChapters.length ? ` (${downloadedChapters.length})` : '';
        appendMenuItem(menu, template, {
            icon: PDF_ICON,
            text: chapter ? texts.save : `${texts.saveSelected}${selectedCount}`,
            isDisabled: !chapter && !downloadedChapters.length,
            onClick: () => (chapter ? savePdf(chapter) : createPdfs(downloadedChapters)),
        });
    };

    /*
     * On some screens the end of a page is not at the end of a pixel, so that the background shines through as a thin line before
     * the next page. The next page covers the end of the previous one instead.
     */
    const READER_STYLE = '[data-is-seamless] > img[alt^="Page #"] { margin-bottom: -1px }';
    const removePageLines = () => {
        document.querySelectorAll('img[alt="Page #1"]').forEach(({ parentElement: pages }) => {
            // pages next to each other are in a flex box, there the margin centers them
            if (!('isSeamless' in pages.dataset) && getComputedStyle(pages).display === 'block') {
                pages.dataset.isSeamless = '';
            }
        });
    };

    const hidePageNumbers = () => {
        if (!/\/manga\/\d+\/chapter\//.test(window.location.pathname)) return;
        document.querySelectorAll('p.MuiTypography-root').forEach((p) => {
            if ('pageNumHidden' in p.dataset) return;
            if (/^\d+\/\d+$/.test(p.textContent.trim())) {
                const stack = p.parentElement?.parentElement;
                if (stack?.classList.contains('MuiStack-root') && getComputedStyle(stack).position === 'fixed') {
                    p.style.display = 'none';
                    p.dataset.pageNumHidden = '';
                }
            }
        });
    };

    let searchFixQuery = '';
    let searchFixPending = false;
    const fixLibrarySearch = () => {
        const params = new URLSearchParams(window.location.search);
        const query = params.get('query')?.trim();
        if (!window.location.pathname.startsWith('/library') || !query || query !== searchFixQuery) {
            document.querySelectorAll('[data-search-fix]').forEach((el) => el.remove());
            searchFixQuery = '';
        }
        if (!query || !window.location.pathname.startsWith('/library')) return;
        if (searchFixQuery === query || searchFixPending || document.querySelector('[data-search-fix]')) return;
        if (document.querySelector('#root a[href^="/manga/"]')) return;
        if (!document.querySelector('#root a[href^="/sources/all/search"]')) return;

        searchFixPending = true;
        searchFixQuery = query;
        graphql(
            'query($f: String!) { mangas(condition: { inLibrary: true }, filter: { title: { likeInsensitive: $f } }) { nodes { id title } } }',
            { f: `%${query}%` },
        )
            .then(({ mangas }) => {
                if (!mangas.nodes.length || document.querySelector('[data-search-fix]')) return;
                const box = create('div');
                box.dataset.searchFix = '';
                box.style.cssText = 'padding:24px;text-align:center';
                mangas.nodes.forEach((manga) => {
                    const link = create('a', { text: manga.title });
                    link.href = `/manga/${manga.id}`;
                    link.style.cssText =
                        'display:inline-block;padding:10px 18px;margin:6px;border-radius:10px;' +
                        'background:rgba(128,128,128,.2);color:inherit;text-decoration:none;font-weight:600;font-size:1rem';
                    box.append(link);
                });
                const globalLink = document.querySelector('#root a[href^="/sources/all/search"]');
                const target = globalLink?.closest('div');
                if (target) {
                    target.prepend(box);
                }
            })
            .catch((e) => console.error('webui-pdf: search', e))
            .finally(() => {
                searchFixPending = false;
            });
    };

    const addSetting = () => {
        const isDownloadSettings = window.location.pathname.endsWith('/settings/download');
        if (!isPdfEnabled || !isDownloadSettings || document.querySelector('[data-pdf-setting]')) {
            return;
        }

        // The first switch of the page is "Save as CBZ archive"
        const template = document.querySelector('#root li .MuiSwitch-root')?.closest('li');
        if (!template) {
            return;
        }

        const row = template.cloneNode(true);
        row.dataset.pdfSetting = '';
        row.querySelector('.MuiListItemText-root .MuiTypography-root').textContent = texts.setting;
        const input = row.querySelector('input');
        const show = (checked) => {
            input.checked = checked;
            input.closest('.MuiSwitch-switchBase').classList.toggle('Mui-checked', checked);
        };
        input.setAttribute('aria-label', texts.setting);
        input.disabled = true;
        show(false);
        input.addEventListener('change', async () => {
            const value = input.checked;
            show(value);
            try {
                await graphql(
                    'mutation($value: Boolean!) { setSettings(input: { settings: { downloadAsPdf: $value } }) { clientMutationId } }',
                    { value },
                );
            } catch (e) {
                show(!value);
                showToast(`${texts.settingFailed} (${e.message})`, 6000);
            }
        });
        template.after(row);

        graphql('{ settings { downloadAsPdf } }')
            .then(({ settings }) => {
                show(settings.downloadAsPdf);
                input.disabled = false;
            })
            .catch(() => row.remove());
    };

    /*
     * The download queue only shows that a download failed. Its rows are links to the series and can be dragged, so presses of the
     * error must not reach them.
     */
    const DOWNLOAD_ERROR_STYLE = `
        [data-download-error] { cursor: pointer; text-decoration: underline; color: #f87171; padding: 8px }
        #download-error { width: min(600px, calc(100vw - 32px)); box-sizing: border-box; padding: 20px; border-radius: 14px;
            border: 1px solid rgba(128, 128, 128, .4) }
        #download-error::backdrop { background: rgba(0, 0, 0, .6) }
        #download-error h2 { margin: 0 0 8px; font-size: 1.25rem }
        #download-error p { margin: 4px 0; font-size: .875rem; overflow-wrap: anywhere }
        #download-error pre { max-height: 50vh; margin: 12px 0; padding: 12px; overflow: auto; border-radius: 10px;
            background: rgba(128, 128, 128, .15); font-size: .8125rem; white-space: pre-wrap; overflow-wrap: anywhere; user-select: text }
        #download-error div { display: flex; justify-content: flex-end; gap: 8px }
        #download-error button { font: inherit; font-size: .875rem; font-weight: 600; color: inherit; cursor: pointer; padding: 8px 14px;
            border-radius: 10px; border: 1px solid rgba(128, 128, 128, .4); background: none }
    `;

    /** The download is only known to the React component of its row */
    const getDownload = (element) => {
        const fiberKey = Object.keys(element).find((key) => key.startsWith('__reactFiber$'));
        for (let fiber = element[fiberKey]; fiber; fiber = fiber.return) {
            const item = fiber.memoizedProps?.item;
            if (item?.chapter && item.state) {
                return item;
            }
        }
        return null;
    };

    // The clipboard API is missing without HTTPS
    const copyText = async (element) => {
        if (navigator.clipboard) {
            await navigator.clipboard.writeText(element.textContent);
            return;
        }
        window.getSelection().selectAllChildren(element);
        if (!document.execCommand('copy')) {
            throw new Error('copy');
        }
    };

    const showDownloadError = async ({ chapter, manga }) => {
        let download;
        try {
            const { downloadStatus } = await graphql(
                '{ downloadStatus { queue { errorMessage tries chapter { id name } manga { title source { displayName } } } } }',
            );
            download = downloadStatus.queue.find((item) => item.chapter.id === chapter.id);
        } catch (e) {
            showToast(`${texts.downloadError} (${e.message})`, 6000);
            return;
        }

        const title = create('h2', { text: texts.downloadError });
        title.id = 'download-error-title';
        const name = [download?.manga.source?.displayName, manga.title, chapter.name].filter(Boolean).join(' – ');
        const message = create('pre', { text: download?.errorMessage ?? texts.noDownloadError });
        const copy = create('button', {
            text: texts.copy,
            onClick: () =>
                copyText(message)
                    .then(() => setText(copy, texts.copied))
                    .catch(() => window.getSelection().selectAllChildren(message)),
        });
        const dialog = create('dialog', {}, [
            title,
            create('p', { text: name }),
            ...(download ? [create('p', { text: texts.attempts(download.tries) })] : []),
            message,
            create('div', {}, [copy, create('button', { text: texts.close, onClick: () => dialog.close() })]),
        ]);
        dialog.id = 'download-error';
        dialog.setAttribute('aria-labelledby', title.id);
        const { backgroundColor, fontFamily, color } = getComputedStyle(document.body);
        Object.assign(dialog.style, { backgroundColor, fontFamily, color });
        dialog.addEventListener('close', () => dialog.remove());
        // a click next to the dialog
        dialog.addEventListener('click', ({ target, clientX, clientY }) => {
            const { left, right, top, bottom } = dialog.getBoundingClientRect();
            if (target === dialog && (clientX < left || clientX > right || clientY < top || clientY > bottom)) {
                dialog.close();
            }
        });
        document.body.append(dialog);
        dialog.showModal();
    };

    const markDownloadErrors = () => {
        if (!window.location.pathname.endsWith('/downloads')) {
            return;
        }
        document.querySelectorAll('#root a.MuiCardActionArea-root').forEach((row) => {
            // The first text is the name of the chapter, the second one the state. Only failed downloads have a button to retry them,
            // next to the ones to drag and to remove them. The state in the React component can be outdated.
            const label = row.querySelectorAll('.MuiTypography-caption')[1];
            const isError = !!label && row.querySelectorAll('button').length > 2;
            row.querySelectorAll('[data-download-error]').forEach((element) => {
                if (element !== label || !isError) {
                    ['data-download-error', 'role', 'tabindex', 'title'].forEach((name) => element.removeAttribute(name));
                }
            });
            if (isError && !('downloadError' in label.dataset)) {
                label.dataset.downloadError = '';
                label.setAttribute('role', 'button');
                label.tabIndex = 0;
                label.title = texts.showDownloadError;
            }
        });
    };

    const handleDownloadError = (event) => {
        const label = event.target.closest?.('[data-download-error]');
        if (!label || (event.type === 'keydown' && event.key !== 'Enter' && event.key !== ' ')) {
            return;
        }
        event.stopPropagation();
        if (event.type !== 'click' && event.type !== 'keydown') {
            return;
        }
        event.preventDefault();
        const download = getDownload(label);
        if (download) {
            showDownloadError(download);
        }
    };
    ['pointerdown', 'mousedown', 'touchstart', 'keydown', 'click'].forEach((type) =>
        window.addEventListener(type, handleDownloadError, { capture: true, passive: false }),
    );

    const loadLanguage = async () => {
        const { metas } = await graphql('{ metas(condition: { key: "webUI_locale" }) { nodes { value } } }');
        const locale = metas.nodes[0]?.value;
        if (locale) {
            texts = TEXTS[locale.slice(0, 2)] ?? TEXTS.en;
        }
    };
    let isLanguageLoaded = false;

    const update = () => {
        document.querySelectorAll('.MuiMenu-list').forEach(addMenuItem);
        addSetting();
        markDownloadErrors();
        removePageLines();
        hidePageNumbers();
        fixLibrarySearch();
        updateNavigation();
        if (panel || getOpenTab()) {
            updatePanel();
        }
    };

    document.addEventListener('DOMContentLoaded', () => {
        document.head.append(create('style', { text: READER_STYLE + DOWNLOAD_ERROR_STYLE }));
        // The WebUI does not always change the page when it changes the URL
        ['popstate', 'resize', 'click'].forEach((type) =>
            window.addEventListener(type, () => {
                setTimeout(() => {
                    updateNavigation();
                    updatePanel();
                });
            }),
        );
        new MutationObserver(() => {
            if (!isLanguageLoaded && document.querySelector('header')) {
                isLanguageLoaded = true;
                loadLanguage()
                    .catch(() => {})
                    .then(resumeProgress)
                    .catch(() => {});
            }
            try {
                update();
            } catch (e) {
                console.error('webui-pdf', e);
            }
        }).observe(document.body, { childList: true, subtree: true });
    });
})();
