package io.techchamps.hivebrain.mcp;

import java.util.Locale;

/** Maakt git-remote-URL's vergelijkbaar: ssh, https en scp-stijl van dezelfde repository geven dezelfde sleutel. */
public final class RemoteUrls {

    private RemoteUrls() {
    }

    public static String normalize(String url) {
        if (url == null) {
            return "";
        }
        String s = url.strip();
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        } else {
            // scp-stijl: git@github.com:acme/api.git
            int colon = s.indexOf(':');
            if (colon > 0 && !s.substring(0, colon).contains("/")) {
                s = s.substring(0, colon) + "/" + s.substring(colon + 1);
            }
        }
        int at = s.indexOf('@');
        if (at >= 0 && at < s.indexOf('/')) {
            s = s.substring(at + 1);
        }
        s = s.toLowerCase(Locale.ROOT);
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.endsWith(".git")) {
            s = s.substring(0, s.length() - 4);
        }
        return s;
    }
}
