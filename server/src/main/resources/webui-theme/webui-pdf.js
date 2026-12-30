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
 * - "Check downloaded chapters" in the toolbar of a manga, fetches missing pages and creates missing PDFs on the server
 * - a switch below "Save as CBZ archive" in the download settings
 * If the WebUI changes and an entry finds no place anymore, it is missing and everything else keeps working.
 */
(() => {
    const TEXTS = {
        en: {
            save: 'Save as PDF',
            saveSelected: 'Create PDFs of selected',
            creating: (done, total) => `Creating PDFs on the server: ${done} / ${total}`,
            created: (count) => `${count} PDFs are ready`,
            repaired: (count) => `${count} of them repaired`,
            createFailed: (count) => `${count} failed`,
            check: 'Check downloaded chapters',
            checking: (done, total) => `Checking chapters: ${done} / ${total}`,
            checked: (count) => `${count} chapters are complete`,
            nothingToCheck: 'No downloaded chapters',
            checkFailed: 'Failed to check the chapters',
            setting: 'Save downloaded chapters as PDF',
            preparing: 'Preparing the PDF…',
            done: 'PDF saved',
            failed: 'Failed to create the PDF',
            settingFailed: 'Failed to save changes',
        },
        fr: {
            save: 'Enregistrer en PDF',
            saveSelected: 'Créer les PDF de la sélection',
            creating: (done, total) => `Création des PDF sur le serveur : ${done} / ${total}`,
            created: (count) => `${count} PDF prêts`,
            repaired: (count) => `dont ${count} réparé${count > 1 ? 's' : ''}`,
            createFailed: (count) => `${count} en échec`,
            check: 'Vérifier les chapitres téléchargés',
            checking: (done, total) => `Vérification des chapitres : ${done} / ${total}`,
            checked: (count) => `${count} chapitres complets`,
            nothingToCheck: 'Aucun chapitre téléchargé',
            checkFailed: 'Impossible de vérifier les chapitres',
            setting: 'Enregistrer les chapitres téléchargés en PDF',
            preparing: 'Préparation du PDF…',
            done: 'PDF enregistré',
            failed: 'Impossible de créer le PDF',
            settingFailed: "Échec de l'enregistrement des modifications",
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
    let isProgressHidden = false;
    const showToast = (message, duration) => {
        if (!toast) {
            toast = document.createElement('div');
            toast.setAttribute('role', 'status');
            toast.style.cssText =
                'position:fixed;left:50%;bottom:88px;transform:translateX(-50%);z-index:2000;padding:12px 20px;' +
                'border-radius:12px;background:#16161f;color:#fff;border:1px solid rgba(255,255,255,.1);' +
                'box-shadow:0 12px 32px rgba(0,0,0,.5);font:500 14px/1.4 inherit;max-width:80vw';
            // The progress can take long, a click hides it until the result is known
            toast.addEventListener('click', () => {
                toast.hidden = true;
                isProgressHidden = true;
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

    let isWatching = false;
    const watchProgress = async (initialStatus, isCheck) => {
        if (isWatching) {
            return;
        }

        isWatching = true;
        isProgressHidden = false;
        try {
            let status = initialStatus;
            while (status.done < status.total) {
                if (!isProgressHidden) {
                    showToast((isCheck ? texts.checking : texts.creating)(status.done, status.total));
                }
                await new Promise((resolve) => {
                    setTimeout(resolve, 1000);
                });
                status = await (await request('v1/chapter/pdf')).json();
            }
            const result = [(isCheck ? texts.checked : texts.created)(status.done - status.failed)];
            if (status.repaired) {
                result.push(texts.repaired(status.repaired));
            }
            if (status.failed) {
                const names = status.failedChapters.slice(0, 10).join(', ');
                const more = status.failedChapters.length > 10 ? '…' : '';
                result.push(`${texts.createFailed(status.failed)} (${names}${more})`);
            }
            showToast(result.join(', '), status.failed ? 60_000 : 6000);
        } finally {
            isWatching = false;
        }
    };

    const createPdfs = async (chapters) => {
        try {
            const response = await request('v1/chapter/pdf', {
                method: 'POST',
                body: new URLSearchParams({ chapterIds: chapters.map(({ id }) => id).join(',') }),
            });
            await watchProgress(await response.json(), false);
        } catch (e) {
            showToast(`${texts.failed} (${e.message})`, 6000);
        }
    };

    const getMangaId = () => /\/manga\/(\d+)\/?$/.exec(window.location.pathname)?.[1];
    const checkManga = async () => {
        try {
            const response = await request(`v1/manga/${getMangaId()}/check-downloads`, { method: 'POST' });
            const status = await response.json();
            if (status.total) {
                await watchProgress(status, true);
            } else {
                showToast(texts.nothingToCheck, 3000);
            }
        } catch (e) {
            showToast(`${texts.checkFailed} (${e.message})`, 6000);
        }
    };

    // The page can be reloaded while the server is still busy
    const resumeProgress = async () => {
        const status = await (await request('v1/chapter/pdf')).json();
        if (status.done < status.total) {
            await watchProgress(status, true);
        }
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
        const template = menu.querySelector('li[role="menuitem"]:last-of-type');
        if (!template || menu.querySelector('[data-pdf]')) {
            return;
        }

        // On small screens the toolbar of a manga is a menu
        if (menu.closest('#chaptersMenu')) {
            if (getMangaId()) {
                appendMenuItem(menu, template, { icon: CHECK_ICON, text: texts.check, onClick: checkManga });
            }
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

    const addCheckButton = () => {
        const button = document.querySelector('[data-check-manga]');
        // The label depends on the language, the icon of "Reload data from source" does not
        const template = getMangaId() && document.querySelector('header button svg path[d^="M17.65 6.35"]')?.closest('button');
        if (!template) {
            button?.remove();
            return;
        }
        if (button) {
            if (button.title !== texts.check) {
                button.title = texts.check;
                button.setAttribute('aria-label', texts.check);
            }
            return;
        }

        const newButton = template.cloneNode(true);
        newButton.dataset.checkManga = '';
        newButton.disabled = false;
        newButton.classList.remove('Mui-disabled', 'Mui-focusVisible');
        newButton.querySelector('.MuiTouchRipple-root')?.remove();
        newButton.title = texts.check;
        newButton.setAttribute('aria-label', texts.check);
        setIcon(newButton, CHECK_ICON);
        newButton.addEventListener('click', checkManga);
        template.after(newButton);
    };

    const addSetting = () => {
        if (!window.location.pathname.endsWith('/settings/download') || document.querySelector('[data-pdf-setting]')) {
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
        addCheckButton();
    };

    document.addEventListener('DOMContentLoaded', () => {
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
