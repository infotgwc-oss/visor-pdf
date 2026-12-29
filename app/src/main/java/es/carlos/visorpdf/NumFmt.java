package es.carlos.visorpdf;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** Pinta los números como los pinta Excel según el formato de la celda. Sin clases de Android. */
final class NumFmt {

    static Locale locale = Locale.getDefault();

    private NumFmt() {
    }

    static boolean es() {
        return locale.getLanguage().equals("es");
    }

    static String TRUE() {
        return es() ? "VERDADERO" : "TRUE";
    }

    static String FALSE() {
        return es() ? "FALSO" : "FALSE";
    }

    static char decimal() {
        return new DecimalFormatSymbols(locale).getDecimalSeparator();
    }

    static String builtin(int id) {
        switch (id) {
            case 1: return "0";
            case 2: return "0.00";
            case 3: return "#,##0";
            case 4: return "#,##0.00";
            case 5: case 37: return "#,##0 \"€\"";
            case 6: case 38: return "#,##0 \"€\"";
            case 7: case 39: return "#,##0.00 \"€\"";
            case 8: case 40: return "#,##0.00 \"€\"";
            case 9: return "0%";
            case 10: return "0.00%";
            case 11: return "0.00E+00";
            case 12: return "# ?/?";
            case 13: return "# ??/??";
            case 14: return "dd/mm/yyyy";
            case 15: return "d-mmm-yy";
            case 16: return "d-mmm";
            case 17: return "mmm-yy";
            case 18: return "h:mm AM/PM";
            case 19: return "h:mm:ss AM/PM";
            case 20: return "h:mm";
            case 21: return "h:mm:ss";
            case 22: return "dd/mm/yyyy h:mm";
            case 41: return "#,##0";
            case 42: return "#,##0 \"€\"";
            case 43: return "#,##0.00";
            case 44: return "#,##0.00 \"€\"";
            case 45: return "mm:ss";
            case 46: return "[h]:mm:ss";
            case 47: return "mm:ss.0";
            case 48: return "##0.0E+0";
            case 49: return "@";
            default: return "General";
        }
    }

    static String general(double v, int digits) {
        if (v == 0) return "0";
        BigDecimal b = new BigDecimal(v).round(new MathContext(digits, RoundingMode.HALF_UP)).stripTrailingZeros();
        double a = Math.abs(v);
        String s;
        if (a >= 1e15 || a < 1e-9) {
            s = b.unscaledValue().abs().toString();
            int e = s.length() - 1 - b.scale();
            s = (v < 0 ? "-" : "") + s.charAt(0) + (s.length() > 1 ? "." + s.substring(1) : "")
                    + "E" + (e < 0 ? "-" : "+") + (Math.abs(e) < 10 ? "0" : "") + Math.abs(e);
        } else {
            s = b.toPlainString();
        }
        return s.replace('.', decimal());
    }

    static List<String> sections(String f) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < f.length(); i++) {
            char c = f.charAt(i);
            if (c == '\\' && i + 1 < f.length()) {
                sb.append(c).append(f.charAt(++i));
                continue;
            }
            if (c == '"') q = !q;
            if (c == ';' && !q) {
                out.add(sb.toString());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        out.add(sb.toString());
        return out;
    }

    /** Las letras del formato que no son texto literal. */
    private static String bare(String f) {
        return f.replaceAll("\"[^\"]*\"", "").replaceAll("\\\\.", "").replaceAll("[_*].", "")
                .replaceAll("\\[(?!h+\\]|m+\\]|s+\\])[^\\]]*\\]", "");
    }

    static boolean isDate(String f) {
        if (f == null || f.equalsIgnoreCase("General")) return false;
        String b = bare(sections(f).get(0)).toLowerCase(Locale.ROOT);
        return b.matches("(?s).*[ymdhs].*") && !b.contains("0") && !b.contains("#") || b.contains("ss.0");
    }

    static String format(double v, String f) {
        try {
            if (f == null || f.isEmpty() || f.equalsIgnoreCase("General") || f.equals("@")) return general(v, 11);
            List<String> s = sections(f);
            String sec = s.get(0);
            boolean neg = v < 0;
            if (sec.contains("[<") || sec.contains("[>") || sec.contains("[=")) {
                sec = s.get(s.size() - 1);
            } else if (v < 0 && s.size() > 1) {
                sec = s.get(1);
                neg = false;
                v = -v;
            } else if (v == 0 && s.size() > 2) {
                sec = s.get(2);
            }
            if (isDate(sec)) return neg ? "########" : date(v, sec);
            String b = bare(sec);
            if (b.trim().equalsIgnoreCase("General")) return (neg ? "-" : "") + general(Math.abs(v), 11);
            if (b.contains("?/")) return general(v, 6);
            return number(Math.abs(v), sec, neg);
        } catch (RuntimeException e) {
            return general(v, 11);
        }
    }

    private static String number(double v, String f, boolean neg) {
        StringBuilder pre = new StringBuilder(), post = new StringBuilder(), pat = new StringBuilder();
        int pct = 0;
        boolean seen = false;
        for (int i = 0; i < f.length(); i++) {
            char c = f.charAt(i);
            StringBuilder lit = seen ? post : pre;
            if (c == '"') {
                int j = f.indexOf('"', i + 1);
                if (j < 0) j = f.length();
                lit.append(f, i + 1, j);
                i = j;
            } else if (c == '\\' && i + 1 < f.length()) {
                lit.append(f.charAt(++i));
            } else if (c == '_' && i + 1 < f.length()) {
                i++;
                lit.append(' ');
            } else if (c == '*' && i + 1 < f.length()) {
                i++;
            } else if (c == '[') {
                int j = f.indexOf(']', i);
                if (j < 0) j = f.length() - 1;
                String in = f.substring(i + 1, j);
                if (in.startsWith("$")) {
                    int d = in.indexOf('-');
                    lit.append(in, 1, d < 0 ? in.length() : d);
                }
                i = j;
            } else if (c == '%') {
                pct++;
                lit.append('%');
            } else if (c == '0' || c == '#' || c == '?' || c == '.' || c == ',') {
                seen = true;
                pat.append(c == '?' ? '#' : c);
            } else if ((c == 'E' || c == 'e') && i + 1 < f.length() && seen) {
                pat.append("E0");
                i++;
                while (i + 1 < f.length() && f.charAt(i + 1) == '0') {
                    pat.append('0');
                    i++;
                }
                if (pat.toString().endsWith("E000")) pat.setLength(pat.length() - 1);
            } else {
                lit.append(c);
            }
        }
        for (int i = 0; i < pct; i++) v *= 100;
        String p = pat.toString();
        String num = "";
        boolean zero = false;
        if (!p.isEmpty()) {
            String ip = p, dp = "";
            int dot = p.indexOf('.');
            if (dot >= 0) {
                ip = p.substring(0, dot);
                dp = p.substring(dot + 1).replace(",", "");
            }
            while (ip.endsWith(",")) {
                ip = ip.substring(0, ip.length() - 1);
                v /= 1000;
            }
            boolean exp = p.contains("E");
            boolean group = ip.contains(",");
            ip = ip.replace(",", "");
            int fz = ip.indexOf('0');
            if (fz >= 0) ip = ip.substring(0, fz) + ip.substring(fz).replace('#', '0');
            if (ip.isEmpty()) ip = "#";
            // DecimalFormat no admite # antes de 0 en los decimales
            int lz = dp.lastIndexOf('0');
            if (!exp && lz >= 0) dp = dp.substring(0, lz).replace('#', '0') + dp.substring(lz);
            if (group) {
                while (ip.length() < 4) ip = "#" + ip;
                ip = ip.substring(0, ip.length() - 3) + "," + ip.substring(ip.length() - 3);
            }
            DecimalFormat df = new DecimalFormat(ip + (dp.isEmpty() ? "" : "." + dp), new DecimalFormatSymbols(locale));
            df.setRoundingMode(RoundingMode.HALF_UP);
            BigDecimal bd = new BigDecimal(v).round(new MathContext(15, RoundingMode.HALF_UP));
            num = df.format(bd);
            zero = !num.matches(".*[1-9].*");
            if (exp && !num.contains("E-")) num = num.replace("E", "E+");
        }
        return (neg && !zero ? "-" : "") + (pre.toString() + num + post).trim();
    }

    private static String date(double v, String f) {
        Calendar c = Formula.date(v);
        java.text.DateFormatSymbols sy = new java.text.DateFormatSymbols(locale);
        String low = bare(f).toLowerCase(Locale.ROOT);
        boolean ampm = low.contains("am/pm") || low.contains("a/p");
        StringBuilder sb = new StringBuilder();
        boolean afterH = false;
        for (int i = 0; i < f.length(); ) {
            char ch = f.charAt(i), k = Character.toLowerCase(ch);
            if (ch == '"') {
                int j = f.indexOf('"', i + 1);
                if (j < 0) j = f.length();
                sb.append(f, i + 1, j);
                i = j + 1;
            } else if (ch == '\\') {
                if (i + 1 < f.length()) sb.append(f.charAt(i + 1));
                i += 2;
            } else if (ch == '_' || ch == '*') {
                i += 2;
            } else if (ch == '[') {
                int j = f.indexOf(']', i);
                if (j < 0) j = f.length() - 1;
                String in = f.substring(i + 1, j).toLowerCase(Locale.ROOT);
                long sec = Math.round(v * 86400);
                if (in.matches("h+")) {
                    sb.append(pad(sec / 3600, in.length()));
                    afterH = true;
                } else if (in.matches("m+")) {
                    sb.append(pad(sec / 60, in.length()));
                } else if (in.matches("s+")) {
                    sb.append(pad(sec, in.length()));
                }
                i = j + 1;
            } else if (f.regionMatches(true, i, "AM/PM", 0, 5)) {
                sb.append(c.get(Calendar.HOUR_OF_DAY) < 12 ? "AM" : "PM");
                i += 5;
            } else if (k == 'y' || k == 'm' || k == 'd' || k == 'h' || k == 's') {
                int j = i;
                while (j < f.length() && Character.toLowerCase(f.charAt(j)) == k) j++;
                int n = j - i;
                if (k == 'y') {
                    sb.append(n <= 2 ? pad(c.get(Calendar.YEAR) % 100, 2) : pad(c.get(Calendar.YEAR), 4));
                } else if (k == 'd') {
                    int wd = c.get(Calendar.DAY_OF_WEEK);
                    sb.append(n <= 2 ? pad(c.get(Calendar.DAY_OF_MONTH), n)
                            : n == 3 ? sy.getShortWeekdays()[wd] : sy.getWeekdays()[wd]);
                } else if (k == 'h') {
                    int h = c.get(Calendar.HOUR_OF_DAY);
                    if (ampm) h = h % 12 == 0 ? 12 : h % 12;
                    sb.append(pad(h, n));
                } else if (k == 's') {
                    sb.append(pad(c.get(Calendar.SECOND), n));
                } else {
                    String rest = f.substring(j).toLowerCase(Locale.ROOT);
                    if (n <= 2 && (afterH || rest.matches("(?s)[^a-z]*s.*"))) {
                        sb.append(pad(c.get(Calendar.MINUTE), n));
                    } else {
                        int m = c.get(Calendar.MONTH);
                        sb.append(n <= 2 ? pad(m + 1, n) : n == 3 ? sy.getShortMonths()[m]
                                : n == 5 ? sy.getMonths()[m].substring(0, 1) : sy.getMonths()[m]);
                    }
                }
                afterH = k == 'h';
                i = j;
            } else if (ch == '.' && i + 1 < f.length() && f.charAt(i + 1) == '0') {
                i++;
                while (i < f.length() && f.charAt(i) == '0') i++;
            } else {
                if (ch != '@') sb.append(ch);
                i++;
            }
        }
        return sb.toString().trim();
    }

    private static String pad(long v, int n) {
        StringBuilder s = new StringBuilder(Long.toString(v));
        while (s.length() < n) s.insert(0, '0');
        return s.toString();
    }
}
