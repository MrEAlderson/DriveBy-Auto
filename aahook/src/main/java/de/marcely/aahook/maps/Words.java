package de.marcely.aahook.maps;

import android.content.Context;

/**
 * The few words we add to Maps' car screen, in the language Maps is shown in. Our resources can't be
 * read from within Maps, so they are kept here. The languages are those of :app.
 */
final class Words {

    static String compass(Context maps) {
        switch (language(maps)) {
            case "de": return "Kompass";
            case "es": return "Brújula";
            case "fr": return "Boussole";
            case "it": return "Bussola";
            case "ko": return "나침반";
            case "pl": return "Kompas";
            case "ru": return "Компас";
            case "tr": return "Pusula";
            case "uk": return "Компас";
            case "vi": return "La bàn";
            default: return "Compass";
        }
    }

    static String switchApp(Context maps) {
        switch (language(maps)) {
            case "de": return "App wechseln";
            case "es": return "Cambiar de aplicación";
            case "fr": return "Changer d’application";
            case "it": return "Cambia app";
            case "ko": return "앱 전환";
            case "pl": return "Zmień aplikację";
            case "ru": return "Сменить приложение";
            case "tr": return "Uygulama değiştir";
            case "uk": return "Змінити додаток";
            case "vi": return "Chuyển ứng dụng";
            default: return "Switch app";
        }
    }

    private static String language(Context maps) {
        return maps.getResources().getConfiguration().getLocales().get(0).getLanguage();
    }

    private Words() {
    }
}
