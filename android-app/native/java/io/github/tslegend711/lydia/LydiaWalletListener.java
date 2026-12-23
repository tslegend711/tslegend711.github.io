package io.github.tslegend711.lydia;

import android.app.Notification;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Legge SOLO le notifiche delle app Wallet scelte (Google Wallet, Samsung Wallet).
 * Non manda nulla da nessuna parte: le mette in coda sul telefono e Lydia le trasforma
 * in spese la prossima volta che si apre.
 */
public class LydiaWalletListener extends NotificationListenerService {
    static final String PREF = "lydia_wallet";
    static final String DEF_PKGS = "com.google.android.apps.walletnfcrel,com.samsung.android.spay,com.samsung.android.samsungpay.gear";

    static String pkgs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("pkgs", DEF_PKGS);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            String pkg = sbn.getPackageName();
            if (pkg == null || !("," + pkgs(this) + ",").contains("," + pkg + ",")) return;
            SharedPreferences p = getSharedPreferences(PREF, Context.MODE_PRIVATE);
            if (!p.getBoolean("on", false)) return;
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            Bundle x = n.extras;
            String title = str(x, Notification.EXTRA_TITLE);
            String text = str(x, Notification.EXTRA_TEXT);
            String big = str(x, Notification.EXTRA_BIG_TEXT);
            String sub = str(x, Notification.EXTRA_SUB_TEXT);
            if (title.isEmpty() && text.isEmpty() && big.isEmpty()) return;
            String key = sbn.getKey() + "|" + sbn.getPostTime();
            String sig = (title + "|" + text + "|" + big).trim();
            synchronized (LydiaWalletListener.class) {
                // la stessa notifica aggiornata più volte arriva di nuovo: tengo solo la prima
                if (sig.equals(p.getString("lastSig", "")) && Math.abs(System.currentTimeMillis() - p.getLong("lastAt", 0)) < 120000) return;
                JSONArray q = new JSONArray(p.getString("queue", "[]"));
                JSONObject o = new JSONObject();
                o.put("id", Long.toString(sbn.getPostTime(), 36) + Integer.toString(Math.abs(sig.hashCode()), 36));
                o.put("pkg", pkg);
                o.put("t", title);
                o.put("x", text);
                o.put("b", big);
                o.put("s", sub);
                o.put("time", sbn.getPostTime());
                q.put(o);
                JSONArray keep = new JSONArray();
                for (int i = Math.max(0, q.length() - 200); i < q.length(); i++) keep.put(q.get(i));
                p.edit().putString("queue", keep.toString()).putString("lastSig", sig).putLong("lastAt", System.currentTimeMillis()).apply();
            }
            if (p.getBoolean("notify", true)) tell(this, title, text, big, sub, sbn.getPostTime(), p.getString("cards", ""));
        } catch (Exception e) {
            // una notifica illeggibile non deve mai far cadere il servizio
        }
    }

    static final java.util.regex.Pattern AMT = java.util.regex.Pattern.compile("(?:(€|EUR|\\$|USD|£|GBP|CHF|₺|TRY|TL|¥|JPY|CNY|AED|SEK|NOK|DKK|PLN|CZK|HUF|AUD|CAD)\\s?(\\d[\\d.,]*\\d|\\d))|(?:(\\d[\\d.,]*\\d|\\d)\\s?(€|EUR|\\$|USD|£|GBP|CHF|₺|TRY|TL|¥|JPY|CNY|AED|SEK|NOK|DKK|PLN|CZK|HUF|AUD|CAD))");
    static final java.util.regex.Pattern CARD = java.util.regex.Pattern.compile("(?:••+|\\*{2,}|…|·{2,}|x{2,}|termina con|ending in)\\s?(\\d{4})", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** Avvisa che Lydia ha visto un pagamento: solo se c'è un importo, mai per rimborsi o pagamenti rifiutati. */
    static void tell(Context c, String title, String text, String big, String sub, long when, String known) {
        try {
            String all = title + " · " + text + " · " + big + " · " + sub;
            String low = all.toLowerCase(java.util.Locale.ITALY);
            if (low.matches("(?s).*(rifiutat|declinat|declined|non riuscit|non è riuscit|failed|annullat|non autorizzat|insufficient|rimbors|refund|accredit).*")) return;
            java.util.regex.Matcher m = null;
            for (String v : new String[]{text, big, title, sub}) {
                java.util.regex.Matcher x = AMT.matcher(v == null ? "" : v);
                if (x.find()) { m = x; break; }
            }
            if (m == null) return;
            String cur = m.group(1) != null ? m.group(1) : m.group(4);
            String num = m.group(2) != null ? m.group(2) : m.group(3);
            String amount = ("€".equals(cur) || "EUR".equals(cur)) ? num + " €" : num + " " + ("₺".equals(cur) || "TL".equals(cur) ? "TRY" : cur);
            String shop = title == null ? "" : AMT.matcher(title).replaceAll("").replaceAll("^[\\s·•:–-]+|[\\s·•:–-]+$", "").trim();
            if (shop.matches("(?i)(google|samsung)\\s*wallet|pagamento.*|payment.*|transazione.*|acquisto.*")) shop = "";
            java.util.regex.Matcher cm = CARD.matcher(all);
            String digits = cm.find() ? cm.group(1) : "";
            // solo carte salvate in Lydia (l'app manda l'elenco; "-" = nessuna carta salvata)
            if (known != null && !known.isEmpty() && !digits.isEmpty() && !("," + known + ",").contains("," + digits + ",")) return;
            String card = digits.isEmpty() ? "" : " con la carta •• " + digits;
            String head = amount + (shop.isEmpty() ? "" : " · " + shop);
            String body = "Lydia ha visto il pagamento" + card + ". Lo aggiunge alle spese appena apri l'app: tocca per controllarlo.";
            LydiaNotify.channel(c);
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
                if (nm != null && nm.getNotificationChannel(CH) == null) {
                    android.app.NotificationChannel ch = new android.app.NotificationChannel(CH, "Pagamenti visti dal Wallet", android.app.NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("Quando Lydia riconosce un pagamento fatto con Google Wallet o Samsung Wallet");
                    nm.createNotificationChannel(ch);
                }
            }
            androidx.core.app.NotificationCompat.Builder b = new androidx.core.app.NotificationCompat.Builder(c, CH)
                .setSmallIcon(R.drawable.ic_stat_lydia)
                .setColor(0xFFD4AF37)
                .setContentTitle(head)
                .setContentText(body)
                .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle().bigText(body))
                .setWhen(when)
                .setShowWhen(true)
                .setAutoCancel(true)
                .setContentIntent(LydiaWidgetProvider.link(c, "movimenti", 7000 + (int) (when % 1000)));
            androidx.core.app.NotificationManagerCompat.from(c).notify(7000 + (int) (Math.abs(when) % 100000), b.build());
        } catch (Exception e) {
            // senza permesso di notifica o con testo strano: nessun avviso, la spesa resta in coda
        }
    }

    static final String CH = "lydia_wallet";

    private static String str(Bundle b, String k) {
        if (b == null) return "";
        CharSequence c = b.getCharSequence(k);
        return c == null ? "" : c.toString();
    }
}
