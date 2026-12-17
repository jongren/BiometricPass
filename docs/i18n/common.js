(function () {
    "use strict";

    var LOCALES = [
        { code: "zh-TW", label: "繁體中文（台灣）", htmlLang: "zh-Hant-TW" },
        { code: "zh-HK", label: "繁體中文（香港）", htmlLang: "zh-Hant-HK" },
        { code: "zh-CN", label: "简体中文", htmlLang: "zh-Hans-CN" },
        { code: "en-US", label: "English", htmlLang: "en-US" },
        { code: "ja-JP", label: "日本語", htmlLang: "ja-JP" },
        { code: "ko-KR", label: "한국어", htmlLang: "ko-KR" },
        { code: "de-DE", label: "Deutsch", htmlLang: "de-DE" },
        { code: "fr-FR", label: "Français", htmlLang: "fr-FR" },
        { code: "es-ES", label: "Español (España)", htmlLang: "es-ES" },
        { code: "es-419", label: "Español (Latinoamérica)", htmlLang: "es-419" },
        { code: "it-IT", label: "Italiano", htmlLang: "it-IT" },
        { code: "pt-BR", label: "Português (Brasil)", htmlLang: "pt-BR" }
    ];

    var VALID_CODES = {};
    for (var i = 0; i < LOCALES.length; i++) {
        VALID_CODES[LOCALES[i].code] = LOCALES[i];
    }

    function normalizeLocale(raw) {
        if (!raw) return null;
        var s = String(raw).trim().replace(/_/g, "-");
        if (VALID_CODES[s]) return s;
        var lower = s.toLowerCase();
        // Exact case-insensitive match
        for (var j = 0; j < LOCALES.length; j++) {
            if (LOCALES[j].code.toLowerCase() === lower) return LOCALES[j].code;
        }
        // Chinese variants
        if (lower.indexOf("zh") === 0) {
            if (lower.indexOf("hk") !== -1 || lower.indexOf("mo") !== -1) return "zh-HK";
            if (lower.indexOf("cn") !== -1 || lower.indexOf("sg") !== -1 || lower.indexOf("hans") !== -1) return "zh-CN";
            return "zh-TW";
        }
        // Spanish variants: ES -> es-ES, all other regions / 419 -> es-419
        if (lower.indexOf("es") === 0) {
            if (lower === "es" || lower === "es-es") return "es-ES";
            return "es-419";
        }
        if (lower.indexOf("ja") === 0) return "ja-JP";
        if (lower.indexOf("ko") === 0) return "ko-KR";
        if (lower.indexOf("de") === 0) return "de-DE";
        if (lower.indexOf("fr") === 0) return "fr-FR";
        if (lower.indexOf("it") === 0) return "it-IT";
        if (lower.indexOf("pt") === 0) return "pt-BR";
        if (lower.indexOf("en") === 0) return "en-US";
        return null;
    }

    function detectInitialLocale() {
        try {
            var params = new URLSearchParams(window.location.search);
            var fromUrl = normalizeLocale(params.get("lang"));
            if (fromUrl) return fromUrl;
        } catch (e) {}

        try {
            var saved = normalizeLocale(window.localStorage.getItem("bp_docs_lang"));
            if (saved) return saved;
        } catch (e) {}

        var navLangs = [];
        if (navigator.languages && navigator.languages.length) {
            navLangs = navigator.languages;
        } else if (navigator.language) {
            navLangs = [navigator.language];
        }
        for (var k = 0; k < navLangs.length; k++) {
            var matched = normalizeLocale(navLangs[k]);
            if (matched) return matched;
        }
        return "en-US";
    }

    function loadLocaleScript(code, callback) {
        window.BP_I18N = window.BP_I18N || {};
        if (window.BP_I18N[code]) {
            callback(window.BP_I18N[code]);
            return;
        }
        var script = document.createElement("script");
        script.src = "i18n/" + code + ".js";
        script.async = true;
        script.onload = function () {
            if (window.BP_I18N && window.BP_I18N[code]) {
                callback(window.BP_I18N[code]);
            } else if (code !== "en-US") {
                loadLocaleScript("en-US", callback);
            }
        };
        script.onerror = function () {
            if (code !== "en-US") {
                loadLocaleScript("en-US", callback);
            }
        };
        document.head.appendChild(script);
    }

    function populateSelect(selectEl, activeCode) {
        if (!selectEl) return;
        selectEl.innerHTML = "";
        for (var i = 0; i < LOCALES.length; i++) {
            var opt = document.createElement("option");
            opt.value = LOCALES[i].code;
            opt.textContent = "🌐 " + LOCALES[i].label;
            if (LOCALES[i].code === activeCode) opt.selected = true;
            selectEl.appendChild(opt);
        }
    }

    function updateUrlLang(code) {
        try {
            var url = new URL(window.location.href);
            url.searchParams.set("lang", code);
            window.history.replaceState(null, "", url.toString());
        } catch (e) {}
    }

    function initPage(pageKey, renderFn) {
        var selectEl = document.getElementById("lang-select");
        var initial = detectInitialLocale();
        populateSelect(selectEl, initial);

        function applyLocale(code, persist) {
            var normalized = normalizeLocale(code) || "en-US";
            if (selectEl) selectEl.value = normalized;
            if (persist) {
                try {
                    window.localStorage.setItem("bp_docs_lang", normalized);
                } catch (e) {}
                updateUrlLang(normalized);
            }
            loadLocaleScript(normalized, function (bundle) {
                document.documentElement.lang = (VALID_CODES[normalized] && VALID_CODES[normalized].htmlLang) || normalized;
                renderFn(normalized, bundle[pageKey], bundle);
            });
        }

        if (selectEl) {
            selectEl.addEventListener("change", function () {
                applyLocale(selectEl.value, true);
            });
        }

        applyLocale(initial, false);
    }

    window.BP_DOCS = {
        LOCALES: LOCALES,
        normalizeLocale: normalizeLocale,
        initPage: initPage
    };
})();
