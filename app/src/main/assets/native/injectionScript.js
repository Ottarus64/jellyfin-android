(() => {
    // Romeserver: mitgenommene Anmeldung/Einstellungen nach einem Adresswechsel (falls das Startskript fehlte)
    try {
        const n = window.NativeInterface;
        const seed = n && n.romeserverStorageSeed && n.romeserverStorageSeed();
        if (seed) {
            const o = JSON.parse(seed);
            for (const k of Object.keys(o)) localStorage.setItem(k, o[k]);
        }
    } catch (e) { /* egal */ }

    const scripts = [
        '/native/nativeshell.js',
        '/native/EventEmitter.js',
        document.currentScript.src.concat('?deferred=true&ts=', Date.now())
    ];
    for (const script of scripts) {
        const scriptElement = document.createElement('script');
        scriptElement.src = script;
        scriptElement.charset = 'utf-8';
        scriptElement.setAttribute('defer', '');
        document.body.appendChild(scriptElement);
    }
    document.currentScript.remove();
})();
