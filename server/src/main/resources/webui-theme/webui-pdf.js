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
 * - A red banner for manga whose source does not have all chapters, above the chapters of the manga and in the download queue. It
 *   searches the missing ones in the other sources and downloads them from there
 * It also removes the thin lines between the pages of the reader.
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
            findMissing: 'Find in other sources',
            missingTitle: 'Missing chapters',
            missingBanner: 'Episodes are missing on this extension',
            missingNumbers: (numbers) => `Missing: ${numbers}`,
            searching: (done, count) => `Searching: ${done} / ${count} sources`,
            searched: (count) => `${count} sources searched`,
            sourcesFailed: (names) => `No answer: ${names}`,
            noSources: 'No other installed extension has this language.',
            noMatches: 'No other source has these chapters.',
            nothingMissing: 'No chapter is missing.',
            downloadChapters: (count) => (count > 1 ? `Download ${count} chapters` : 'Download 1 chapter'),
            downloadAdded: 'Added to the downloads',
            covered: 'Already chosen in another source',
            missingHint: 'The chapters are saved in the series of the other source, which gets added to the library.',
            searchFailed: 'Failed to search the chapters',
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
            findMissing: 'Chercher ailleurs',
            missingTitle: 'Chapitres manquants',
            missingBanner: 'Épisodes manquants sur cette extension',
            missingNumbers: (numbers) => `Manquants : ${numbers}`,
            searching: (done, count) => `Recherche : ${done} / ${count} sources`,
            searched: (count) => `${count} sources vérifiées`,
            sourcesFailed: (names) => `Sans réponse : ${names}`,
            noSources: 'Aucune autre extension installée dans cette langue.',
            noMatches: "Aucune autre source n'a ces chapitres.",
            nothingMissing: 'Aucun chapitre ne manque.',
            downloadChapters: (count) => (count > 1 ? `Télécharger ${count} chapitres` : 'Télécharger 1 chapitre'),
            downloadAdded: 'Ajouté aux téléchargements',
            covered: 'Déjà choisis dans une autre source',
            missingHint: "Les chapitres sont rangés dans la série de l'autre source, qui est ajoutée à la bibliothèque.",
            searchFailed: 'Impossible de chercher les chapitres',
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

    const MISSING_STYLE = `
        #missing-chapters { box-sizing: border-box; width: min(640px, calc(100vw - 24px)); max-height: 85dvh; overflow: auto; padding: 20px;
            border: 1px solid rgba(128, 128, 128, .3); border-radius: 20px }
        #missing-chapters::backdrop { background: rgba(0, 0, 0, .6) }
        #missing-chapters h2 { margin: 0 0 8px; font-size: 1.25rem }
        #missing-chapters p { margin: 4px 0; font-size: .875rem; overflow-wrap: anywhere }
        #missing-chapters p:empty { display: none }
        #missing-chapters .missing-muted { opacity: .7 }
        #missing-chapters article { margin: 12px 0; padding: 14px; border-radius: 14px; background: rgba(128, 128, 128, .12) }
        #missing-chapters a { color: inherit; font-weight: 700 }
        #missing-chapters button { font: inherit; font-size: .875rem; font-weight: 600; color: inherit; cursor: pointer;
            padding: 6px 12px; border-radius: 10px; border: 1px solid rgba(128, 128, 128, .4); background: none }
        #missing-chapters button:disabled { opacity: .5; cursor: default }
        #missing-chapters article button { margin-top: 8px }
        #missing-chapters footer { text-align: right }
        :has(> .missing-banner[data-manga]) { flex-wrap: wrap }
        .missing-banner { box-sizing: border-box; display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; margin: 8px;
            padding: 10px 14px; border-radius: 12px; background: #c62828; color: #fff; font-size: .875rem; overflow-wrap: anywhere }
        .missing-banner[data-manga] { flex: 1 0 100%; margin: 8px 0 }
        .missing-banner div { flex: 1 1 200px }
        .missing-banner strong { display: block; font-size: 1rem }
        .missing-banner button { font: inherit; font-weight: 700; color: #c62828; cursor: pointer; padding: 6px 14px; border: none;
            border-radius: 10px; background: #fff }
    `;
    const SEARCHES_IN_PARALLEL = 4;

    /** For example "1-39, 41, 42.5" */
    const formatNumbers = (numbers) => {
        const ranges = [];
        numbers.forEach((number) => {
            const last = ranges.at(-1);
            if (last && number === last[1] + 1) {
                last[1] = number;
            } else {
                ranges.push([number, number]);
            }
        });
        return ranges.map(([start, end]) => (start === end ? start : `${start}-${end}`)).join(', ');
    };

    const findMissingChapters = async (mangaId) => {
        document.querySelector('#missing-chapters')?.remove();
        const numbers = create('p');
        const status = create('p', { className: 'missing-muted' });
        const failedSources = create('p', { className: 'missing-muted' });
        const list = create('div');
        const dialog = create('dialog', {}, [
            create('h2', { text: texts.missingTitle }),
            numbers,
            status,
            list,
            failedSources,
            create('p', { className: 'missing-muted', text: texts.missingHint }),
            create('footer', {}, [create('button', { text: texts.close, onClick: () => dialog.close() })]),
        ]);
        dialog.id = 'missing-chapters';
        const { fontFamily, color, backgroundColor } = getComputedStyle(document.body);
        Object.assign(dialog.style, { fontFamily, color, backgroundColor });
        // a click next to the dialog
        dialog.addEventListener('click', ({ target }) => target === dialog && dialog.close());
        dialog.addEventListener('close', () => dialog.remove());
        // "back" of the browser changes the page below
        window.addEventListener('popstate', () => dialog.close(), { once: true });
        document.body.append(dialog);
        dialog.showModal();

        // chapters that were chosen in one source are not offered by the others anymore
        const chosenNumbers = new Set();
        const rows = [];
        const updateRows = () => rows.forEach((updateMissingRow) => updateMissingRow());

        const addMatch = (source, match) => {
            let isAdded = false;
            const getChapters = () => match.chapters.filter(({ number }) => !chosenNumbers.has(number));
            const link = create('a', { text: match.title });
            link.href = new URL(`manga/${match.mangaId}`, document.baseURI);
            link.target = '_blank';
            const button = create('button', {
                onClick: async () => {
                    const chapters = getChapters();
                    button.disabled = true;
                    try {
                        await request('v1/chapter/missing', {
                            method: 'POST',
                            body: new URLSearchParams({ chapterIds: chapters.map(({ id }) => id).join(',') }),
                        });
                        isAdded = true;
                        chapters.forEach(({ number }) => chosenNumbers.add(number));
                    } catch (e) {
                        status.textContent = `${texts.searchFailed} (${e.message})`;
                    }
                    updateRows();
                },
            });
            rows.push(() => {
                const { length } = getChapters();
                button.disabled = isAdded || !length;
                button.textContent = isAdded ? texts.downloadAdded : length ? texts.downloadChapters(length) : texts.covered;
            });
            const row = create('article', {}, [
                link,
                create('p', { className: 'missing-muted', text: source.name }),
                create('p', { text: formatNumbers(match.chapters.map(({ number }) => number)) }),
                button,
            ]);
            row.dataset.count = match.chapters.length;
            // the source with the most chapters first
            const next = [...list.children].find(({ dataset }) => Number(dataset.count) < match.chapters.length);
            list.insertBefore(row, next ?? null);
            updateRows();
        };

        try {
            const info = await (await request(`v1/manga/${mangaId}/missing`)).json();
            if (!info.numbers.length || !info.sources.length) {
                status.textContent = info.numbers.length ? texts.noSources : texts.nothingMissing;
                return;
            }

            numbers.textContent = texts.missingNumbers(formatNumbers(info.numbers));
            const waitingSources = [...info.sources];
            const failedNames = [];
            let doneCount = 0;
            const showProgress = () => {
                status.textContent = texts.searching(doneCount, info.sources.length);
            };
            showProgress();
            const searchNext = async () => {
                while (waitingSources.length && dialog.isConnected) {
                    const source = waitingSources.shift();
                    try {
                        const matches = await (await request(`v1/manga/${mangaId}/missing/${source.id}`)).json();
                        matches.forEach((match) => addMatch(source, match));
                    } catch {
                        failedNames.push(source.name);
                        failedSources.textContent = texts.sourcesFailed(failedNames.join(', '));
                    }
                    doneCount++;
                    showProgress();
                }
            };
            await Promise.all(Array.from({ length: SEARCHES_IN_PARALLEL }, searchNext));
            status.textContent = list.childElementCount ? texts.searched(doneCount) : texts.noMatches;
        } catch (e) {
            status.textContent = `${texts.searchFailed} (${e.message})`;
        }
    };

    const createMissingBanner = (mangaId, title, numbers) => {
        const banner = create('div', { className: 'missing-banner' }, [
            create('div', {}, [
                create('strong', { text: `⚠ ${texts.missingBanner}` }),
                create('span', { text: `${title ? `${title} – ` : ''}${texts.missingNumbers(formatNumbers(numbers))}` }),
            ]),
            create('button', { text: texts.findMissing, onClick: () => findMissingChapters(mangaId) }),
        ]);
        banner.setAttribute('role', 'alert');
        return banner;
    };

    /** The missing chapters of the open manga. The numbers of the WebUI are not used, they include chapters that a filter hides. */
    let openManga = { key: '', numbers: [] };
    const updateMangaBanner = () => {
        const mangaId = /\/manga\/(\d+)\/?$/.exec(window.location.pathname)?.[1];
        const chapterCount = mangaId && document.querySelector('#root h3.MuiTypography-h5');
        const key = chapterCount ? `${mangaId} ${chapterCount.textContent} ${texts.missingBanner}` : '';
        if (key !== openManga.key) {
            const manga = { key, numbers: [] };
            openManga = manga;
            if (key) {
                request(`v1/manga/${mangaId}/missing`)
                    .then((response) => response.json())
                    .then(({ numbers }) => {
                        manga.numbers = numbers;
                        updateMangaBanner();
                    })
                    // for example without the permission to download
                    .catch(() => {});
            }
        }

        const banner = document.querySelector('.missing-banner[data-manga]');
        const header = chapterCount?.parentElement.parentElement;
        if (banner?.dataset.manga === key && banner.parentElement === header) {
            return;
        }
        banner?.remove();
        if (openManga.numbers.length) {
            const newBanner = createMissingBanner(mangaId, '', openManga.numbers);
            newBanner.dataset.manga = key;
            header.append(newBanner);
        }
    };

    const QUEUE_REFRESH_INTERVAL = 5000;
    /** The missing chapters by the id of each manga that was in the download queue since the page is open */
    const queuedMangas = new Map();
    let queueTimeout;
    const loadQueuedMangas = async () => {
        const { downloadStatus } = await graphql('{ downloadStatus { queue { manga { id title } } } }');
        const mangas = new Map(downloadStatus.queue.map(({ manga }) => [manga.id, manga.title]));
        for (const [id, title] of mangas) {
            if (!queuedMangas.has(id)) {
                const { numbers } = await (await request(`v1/manga/${id}/missing`)).json();
                queuedMangas.set(id, { title, numbers });
            }
        }
    };
    const updateQueueBanners = () => {
        const isOpen = /\/downloads\/?$/.test(window.location.pathname);
        const main = isOpen && document.querySelector('#root main');
        let list = document.querySelector('#missing-queue');
        if (!main) {
            list?.remove();
            if (!isOpen) {
                queuedMangas.clear();
            }
            return;
        }

        if (!queueTimeout) {
            queueTimeout = setTimeout(() => {
                queueTimeout = undefined;
                updateQueueBanners();
            }, QUEUE_REFRESH_INTERVAL);
            loadQueuedMangas()
                .catch(() => {})
                .then(updateQueueBanners);
        }

        const mangas = [...queuedMangas].filter(([, { numbers }]) => numbers.length);
        const key = `${mangas.map(([id]) => id)} ${texts.missingBanner}`;
        if (list?.dataset.key === key && list.parentElement === main) {
            return;
        }
        list?.remove();
        if (mangas.length) {
            list = create(
                'div',
                {},
                mangas.map(([id, { title, numbers }]) => createMissingBanner(id, title, numbers)),
            );
            list.id = 'missing-queue';
            list.dataset.key = key;
            main.prepend(list);
        }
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
        removePageLines();
        updateMangaBanner();
        updateQueueBanners();
        updateNavigation();
        if (panel || getOpenTab()) {
            updatePanel();
        }
    };

    document.addEventListener('DOMContentLoaded', () => {
        document.head.append(create('style', { text: READER_STYLE + MISSING_STYLE }));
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
