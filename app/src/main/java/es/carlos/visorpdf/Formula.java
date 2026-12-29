package es.carlos.visorpdf;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Fórmulas de Excel: las traduce entre la forma del archivo (SUM(A1,B1)) y la española
 * (SUMA(A1;B1)), mueve sus referencias y las calcula. Sin clases de Android.
 */
final class Formula {

    private Formula() {
    }

    // ------------------------------------------------------------------ valores

    /** Error de Excel (#DIV/0!, #N/A…). */
    static final class Err {
        final String code;

        Err(String c) {
            code = c;
        }

        @Override
        public String toString() {
            return code;
        }
    }

    static final Err DIV0 = new Err("#DIV/0!"), VALUE = new Err("#VALUE!"), REF = new Err("#REF!"),
            NAME = new Err("#NAME?"), NA = new Err("#N/A"), NUM = new Err("#NUM!"), CYCLE = new Err("#REF!");

    /** La fórmula usa algo que esta app no sabe calcular: se deja el resultado que traía el archivo. */
    static final class Unsupported extends RuntimeException {
        Unsupported(String m) {
            super(m, null, false, false);
        }
    }

    private static final class Fail extends RuntimeException {
        final Err err;

        Fail(Err e) {
            super(e.code, null, false, false);
            err = e;
        }
    }

    /** De dónde salen los datos al calcular. */
    interface Source {
        /** Índice de la hoja o -1. */
        int sheet(String name);

        /** Double, String, Boolean, Err o null (vacía). */
        Object value(int sheet, int row, int col);

        int lastRow(int sheet);

        int lastCol(int sheet);
    }

    // ------------------------------------------------------------------ trocear

    static final int NUM_T = 0, STR = 1, REF_T = 2, FUNC = 3, WORD = 4, OP = 5, SEP = 6, OPEN = 7, CLOSE = 8,
            SHEET = 9, SPACE = 10, ERR_T = 11, OTHER = 12;

    static final class Tok {
        final int type;
        String s;

        Tok(int t, String s) {
            type = t;
            this.s = s;
        }
    }

    /** es = escrita a la española: ; separa argumentos y , es el decimal. */
    static List<Tok> lex(String f, boolean es) {
        List<Tok> out = new ArrayList<>();
        int i = 0, n = f.length();
        while (i < n) {
            char c = f.charAt(i);
            int st = i;
            if (c == '"') {
                i++;
                while (i < n) {
                    if (f.charAt(i) == '"') {
                        if (i + 1 < n && f.charAt(i + 1) == '"') i++;
                        else break;
                    }
                    i++;
                }
                i = Math.min(n, i + 1);
                out.add(new Tok(STR, f.substring(st, i)));
            } else if (c == '\'') {
                i++;
                while (i < n) {
                    if (f.charAt(i) == '\'') {
                        if (i + 1 < n && f.charAt(i + 1) == '\'') i++;
                        else break;
                    }
                    i++;
                }
                i = Math.min(n, i + 1);
                if (i < n && f.charAt(i) == '!') {
                    i++;
                    out.add(new Tok(SHEET, f.substring(st, i)));
                } else {
                    out.add(new Tok(OTHER, f.substring(st, i)));
                }
            } else if (Character.isDigit(c) || (c == '.' && i + 1 < n && Character.isDigit(f.charAt(i + 1)))) {
                boolean dot = false;
                while (i < n) {
                    char d = f.charAt(i);
                    if (Character.isDigit(d)) {
                        i++;
                    } else if (!dot && (d == '.' || (es && d == ',')) && i + 1 <= n
                            && (d == '.' || (i + 1 < n && Character.isDigit(f.charAt(i + 1))))) {
                        dot = true;
                        i++;
                    } else if ((d == 'e' || d == 'E') && i + 1 < n && (Character.isDigit(f.charAt(i + 1))
                            || ((f.charAt(i + 1) == '+' || f.charAt(i + 1) == '-') && i + 2 < n
                            && Character.isDigit(f.charAt(i + 2))))) {
                        i += 2;
                    } else {
                        break;
                    }
                }
                String t = f.substring(st, i);
                if (i < n && f.charAt(i) == ':' && !dot) {
                    // filas enteras, 3:7
                    int j = i + 1;
                    while (j < n && Character.isDigit(f.charAt(j))) j++;
                    if (j > i + 1) {
                        out.add(new Tok(OTHER, f.substring(st, j)));
                        i = j;
                        continue;
                    }
                }
                out.add(new Tok(NUM_T, t.replace(',', '.')));
            } else if (Character.isLetter(c) || c == '_' || c == '$' || c == '\\') {
                while (i < n) {
                    char d = f.charAt(i);
                    if (Character.isLetterOrDigit(d) || d == '_' || d == '$' || d == '.' || d == '\\') i++;
                    else break;
                }
                String t = f.substring(st, i);
                if (i < n && f.charAt(i) == '!') {
                    i++;
                    out.add(new Tok(SHEET, t + "!"));
                } else if (i < n && f.charAt(i) == '(') {
                    out.add(new Tok(FUNC, t));
                } else if (parseRef(t) != null) {
                    out.add(new Tok(REF_T, t));
                } else {
                    out.add(new Tok(WORD, t));
                }
            } else if (c == '#') {
                i++;
                while (i < n && (Character.isLetterOrDigit(f.charAt(i)) || "/!?¡¿".indexOf(f.charAt(i)) >= 0)) i++;
                out.add(new Tok(ERR_T, f.substring(st, i)));
            } else if (c == ' ' || c == '\n' || c == '\t' || c == '\r') {
                i++;
                out.add(new Tok(SPACE, String.valueOf(c)));
            } else if (c == '(') {
                i++;
                out.add(new Tok(OPEN, "("));
            } else if (c == ')') {
                i++;
                out.add(new Tok(CLOSE, ")"));
            } else if (c == ',' || c == ';') {
                i++;
                out.add(new Tok(SEP, ","));
            } else if ((c == '<' || c == '>') && i + 1 < n
                    && (f.charAt(i + 1) == '=' || (c == '<' && f.charAt(i + 1) == '>'))) {
                i += 2;
                out.add(new Tok(OP, f.substring(st, i)));
            } else if ("+-*/^&=<>%:".indexOf(c) >= 0) {
                i++;
                out.add(new Tok(OP, String.valueOf(c)));
            } else {
                i++;
                out.add(new Tok(OTHER, String.valueOf(c)));
            }
        }
        return out;
    }

    /** {fila, columna, 1 si $fila, 1 si $columna} con base 0, o null si no es una celda. */
    static int[] parseRef(String s) {
        int i = 0, n = s.length(), ac = 0, ar = 0, col = 0, row = 0;
        if (i < n && s.charAt(i) == '$') {
            ac = 1;
            i++;
        }
        int st = i;
        while (i < n) {
            char c = Character.toUpperCase(s.charAt(i));
            if (c < 'A' || c > 'Z') break;
            col = col * 26 + (c - 'A' + 1);
            if (++i - st > 3) return null;
        }
        if (i == st) return null;
        if (i < n && s.charAt(i) == '$') {
            ar = 1;
            i++;
        }
        int rs = i;
        while (i < n && Character.isDigit(s.charAt(i)) && i - rs < 8) row = row * 10 + (s.charAt(i++) - '0');
        if (i == rs || i != n || row < 1 || row > 1048576 || col > 16384) return null;
        return new int[]{row - 1, col - 1, ar, ac};
    }

    static String colName(int c) {
        StringBuilder sb = new StringBuilder();
        for (c++; c > 0; c = (c - 1) / 26) sb.insert(0, (char) ('A' + (c - 1) % 26));
        return sb.toString();
    }

    static String refName(int r, int c) {
        return colName(c) + (r + 1);
    }

    private static String refText(int[] q) {
        return (q[3] == 1 ? "$" : "") + colName(q[1]) + (q[2] == 1 ? "$" : "") + (q[0] + 1);
    }

    private static int colOnly(String s) {
        String t = s.startsWith("$") ? s.substring(1) : s;
        if (t.isEmpty() || t.length() > 3) return -1;
        int c = 0;
        for (int i = 0; i < t.length(); i++) {
            char k = Character.toUpperCase(t.charAt(i));
            if (k < 'A' || k > 'Z') return -1;
            c = c * 26 + (k - 'A' + 1);
        }
        return c > 16384 ? -1 : c - 1;
    }

    // ------------------------------------------------------------------ español <-> archivo

    private static final String[][] NAMES = {
            {"SUM", "SUMA"}, {"AVERAGE", "PROMEDIO"}, {"MIN", "MIN"}, {"MAX", "MAX"},
            {"COUNT", "CONTAR"}, {"COUNTA", "CONTARA"}, {"COUNTBLANK", "CONTAR.BLANCO"},
            {"IF", "SI"}, {"IFERROR", "SI.ERROR"}, {"AND", "Y"}, {"OR", "O"}, {"NOT", "NO"},
            {"ROUND", "REDONDEAR"}, {"ROUNDUP", "REDONDEAR.MAS"}, {"ROUNDDOWN", "REDONDEAR.MENOS"},
            {"INT", "ENTERO"}, {"TRUNC", "TRUNCAR"}, {"ABS", "ABS"}, {"SQRT", "RAIZ"}, {"POWER", "POTENCIA"},
            {"MOD", "RESIDUO"}, {"PRODUCT", "PRODUCTO"}, {"SUMPRODUCT", "SUMAPRODUCTO"}, {"PI", "PI"},
            {"SUMIF", "SUMAR.SI"}, {"COUNTIF", "CONTAR.SI"}, {"AVERAGEIF", "PROMEDIO.SI"},
            {"SUMIFS", "SUMAR.SI.CONJUNTO"}, {"COUNTIFS", "CONTAR.SI.CONJUNTO"},
            {"VLOOKUP", "BUSCARV"}, {"HLOOKUP", "BUSCARH"}, {"INDEX", "INDICE"}, {"MATCH", "COINCIDIR"},
            {"MEDIAN", "MEDIANA"}, {"LARGE", "K.ESIMO.MAYOR"}, {"SMALL", "K.ESIMO.MENOR"},
            {"SUBTOTAL", "SUBTOTALES"}, {"TODAY", "HOY"}, {"NOW", "AHORA"}, {"DATE", "FECHA"},
            {"DAY", "DIA"}, {"MONTH", "MES"}, {"YEAR", "AÑO"}, {"HOUR", "HORA"}, {"MINUTE", "MINUTO"},
            {"WEEKDAY", "DIASEM"}, {"EDATE", "FECHA.MES"}, {"EOMONTH", "FIN.MES"},
            {"CONCATENATE", "CONCATENAR"}, {"CONCAT", "CONCAT"}, {"LEFT", "IZQUIERDA"}, {"RIGHT", "DERECHA"},
            {"MID", "EXTRAE"}, {"LEN", "LARGO"}, {"UPPER", "MAYUSC"}, {"LOWER", "MINUSC"},
            {"PROPER", "NOMPROPIO"}, {"TRIM", "ESPACIOS"}, {"FIND", "ENCONTRAR"}, {"SEARCH", "HALLAR"},
            {"SUBSTITUTE", "SUSTITUIR"}, {"VALUE", "VALOR"}, {"TEXT", "TEXTO"},
            {"ISBLANK", "ESBLANCO"}, {"ISNUMBER", "ESNUMERO"}, {"ISTEXT", "ESTEXTO"}, {"ISERROR", "ESERROR"},
            {"ROW", "FILA"}, {"COLUMN", "COLUMNA"}, {"TRUE", "VERDADERO"}, {"FALSE", "FALSO"},
            {"STDEV", "DESVEST"}, {"RANK", "JERARQUIA"}, {"CHOOSE", "ELEGIR"},
            // estas se traducen, aunque no se calculen aquí
            {"INDIRECT", "INDIRECTO"}, {"OFFSET", "DESREF"}, {"LOOKUP", "BUSCAR"}, {"XLOOKUP", "BUSCARX"},
            {"DATEDIF", "SIFECHA"}, {"PMT", "PAGO"}, {"NETWORKDAYS", "DIAS.LAB"}, {"WORKDAY", "DIA.LAB"},
            {"TEXTJOIN", "UNIRCADENAS"}, {"RAND", "ALEATORIO"}, {"RANDBETWEEN", "ALEATORIO.ENTRE"},
    };
    private static final Map<String, String> TO_ES = new HashMap<>(), TO_EN = new HashMap<>();
    /** Las que solo existen con este nombre en el archivo. */
    private static final Set<String> XLFN = new HashSet<>();

    static {
        for (String[] n : NAMES) {
            TO_ES.put(n[0], n[1]);
            TO_EN.put(plain(n[1]), n[0]);
        }
        XLFN.add("CONCAT");
        XLFN.add("TEXTJOIN");
        XLFN.add("XLOOKUP");
    }

    private static String plain(String s) {
        return s.toUpperCase(Locale.ROOT).replace('Á', 'A').replace('É', 'E').replace('Í', 'I')
                .replace('Ó', 'O').replace('Ú', 'U');
    }

    private static final String[][] ERRS = {{"#VALUE!", "#¡VALOR!"}, {"#REF!", "#¡REF!"}, {"#NAME?", "#¿NOMBRE?"},
            {"#DIV/0!", "#¡DIV/0!"}, {"#NUM!", "#¡NUM!"}};

    static String errText(String code, boolean es) {
        if (es) for (String[] e : ERRS) if (e[0].equals(code)) return e[1];
        return code;
    }

    /** Lo que escribe la persona (sin el =) pasado a la forma del archivo. */
    static String toFile(String f, boolean es) {
        StringBuilder sb = new StringBuilder();
        for (Tok t : lex(f, es)) {
            switch (t.type) {
                case FUNC: {
                    String p = plain(t.s), en = TO_EN.get(p);
                    // un nombre inglés también vale
                    if (en == null || (!es && TO_ES.containsKey(p))) en = TO_ES.containsKey(p) ? p : t.s.toUpperCase(Locale.ROOT);
                    sb.append(XLFN.contains(en) ? "_xlfn." + en : en);
                    break;
                }
                case WORD: {
                    String p = plain(t.s);
                    sb.append(p.equals("VERDADERO") ? "TRUE" : p.equals("FALSO") ? "FALSE" : t.s);
                    break;
                }
                case REF_T:
                    sb.append(t.s.toUpperCase(Locale.ROOT));
                    break;
                case ERR_T: {
                    String s = t.s;
                    for (String[] e : ERRS) if (e[1].equalsIgnoreCase(s)) s = e[0];
                    sb.append(s);
                    break;
                }
                default:
                    sb.append(t.s);
            }
        }
        // paréntesis que se han quedado sin cerrar, como hace Excel
        int open = 0;
        for (Tok t : lex(sb.toString(), false)) open += t.type == OPEN ? 1 : t.type == CLOSE ? -1 : 0;
        for (; open > 0; open--) sb.append(')');
        return sb.toString();
    }

    /** La fórmula del archivo tal y como se enseña para editarla. */
    static String toUser(String f, boolean es) {
        StringBuilder sb = new StringBuilder();
        for (Tok t : lex(f, false)) {
            String s = t.s;
            if (t.type == FUNC) {
                String k = s.toUpperCase(Locale.ROOT);
                if (k.startsWith("_XLFN.")) k = s = k.substring(6);
                if (es && TO_ES.containsKey(k)) s = TO_ES.get(k);
            } else if (es) {
                if (t.type == SEP) s = ";";
                else if (t.type == NUM_T) s = s.replace('.', ',');
                else if (t.type == ERR_T) s = errText(s, true);
                else if (t.type == WORD && s.equalsIgnoreCase("TRUE")) s = "VERDADERO";
                else if (t.type == WORD && s.equalsIgnoreCase("FALSE")) s = "FALSO";
            }
            sb.append(s);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ mover referencias

    /** Al copiar una fórmula a otra celda: se mueven las referencias que no llevan $. */
    static String translate(String f, int dr, int dc) {
        StringBuilder sb = new StringBuilder();
        List<Tok> l = lex(f, false);
        for (int i = 0; i < l.size(); i++) {
            Tok t = l.get(i);
            if (t.type == REF_T) {
                int[] q = parseRef(t.s);
                if (q[2] == 0) q[0] += dr;
                if (q[3] == 0) q[1] += dc;
                sb.append(q[0] < 0 || q[1] < 0 ? "#REF!" : refText(q));
            } else if (t.type == WORD && isColRange(l, i) && !t.s.startsWith("$")) {
                int c = colOnly(t.s) + dc;
                sb.append(c < 0 ? "#REF!" : colName(c));
            } else {
                sb.append(t.s);
            }
        }
        return sb.toString();
    }

    private static boolean isColRange(List<Tok> l, int i) {
        if (colOnly(l.get(i).s) < 0) return false;
        boolean next = i + 2 < l.size() && l.get(i + 1).s.equals(":") && l.get(i + 2).type == WORD
                && colOnly(l.get(i + 2).s) >= 0;
        boolean prev = i >= 2 && l.get(i - 1).s.equals(":") && l.get(i - 2).type == WORD
                && colOnly(l.get(i - 2).s) >= 0;
        return next || prev;
    }

    /**
     * Al insertar (n > 0) o quitar (n < 0) filas o columnas en la hoja target a partir de "at".
     * home = hoja en la que vive la fórmula.
     */
    static String shift(String f, String home, String target, boolean rows, int at, int n) {
        StringBuilder sb = new StringBuilder();
        List<Tok> l = lex(f, false);
        String sheet = home;
        for (int i = 0; i < l.size(); i++) {
            Tok t = l.get(i);
            if (t.type == SHEET) {
                sheet = unquote(t.s);
                sb.append(t.s);
                continue;
            }
            boolean mine = sheet.equalsIgnoreCase(target);
            boolean range = i + 2 < l.size() && l.get(i + 1).s.equals(":");
            if (mine && t.type == REF_T) {
                int[] a = parseRef(t.s);
                if (range && l.get(i + 2).type == REF_T) {
                    int[] b = parseRef(l.get(i + 2).s);
                    int k = rows ? 0 : 1;
                    int[] m = shiftSpan(a[k], b[k], at, n);
                    if (m == null) {
                        sb.append("#REF!");
                    } else {
                        a[k] = m[0];
                        b[k] = m[1];
                        sb.append(refText(a)).append(':').append(refText(b));
                    }
                    i += 2;
                } else {
                    int k = rows ? 0 : 1;
                    int[] m = shiftSpan(a[k], a[k], at, n);
                    if (m == null) sb.append("#REF!");
                    else {
                        a[k] = m[0];
                        sb.append(refText(a));
                    }
                }
            } else if (mine && !rows && t.type == WORD && isColRange(l, i) && range) {
                String u = l.get(i + 2).s;
                int[] m = shiftSpan(colOnly(t.s), colOnly(u), at, n);
                if (m == null) sb.append("#REF!");
                else sb.append(t.s.startsWith("$") ? "$" : "").append(colName(m[0])).append(':')
                        .append(u.startsWith("$") ? "$" : "").append(colName(m[1]));
                i += 2;
            } else if (mine && rows && t.type == OTHER && t.s.matches("\\d+:\\d+")) {
                String[] p = t.s.split(":");
                int[] m = shiftSpan(Integer.parseInt(p[0]) - 1, Integer.parseInt(p[1]) - 1, at, n);
                sb.append(m == null ? "#REF!" : (m[0] + 1) + ":" + (m[1] + 1));
            } else {
                sb.append(t.s);
            }
            if (!(i + 1 < l.size() && l.get(i + 1).s.equals(":"))) sheet = home;
        }
        return sb.toString();
    }

    /** null si el tramo desaparece entero. */
    static int[] shiftSpan(int a, int b, int at, int n) {
        if (a > b) {
            int x = a;
            a = b;
            b = x;
        }
        if (n >= 0) return new int[]{a >= at ? a + n : a, b >= at ? b + n : b};
        int k = -n, end = at + k; // se quitan [at, end)
        if (a >= at && b < end) return null;
        int na = a < at ? a : a < end ? at : a - k;
        int nb = b < at ? b : b < end ? at - 1 : b - k;
        return new int[]{na, nb};
    }

    private static String unquote(String s) {
        s = s.substring(0, s.length() - 1);
        if (s.startsWith("'")) s = s.substring(1, s.length() - 1).replace("''", "'");
        return s;
    }

    // ------------------------------------------------------------------ calcular

    private static final class Area {
        int sheet, r1, c1, r2, c2;
    }

    private interface Node {
        /** Un valor suelto o un Area. */
        Object eval(Ctx x);
    }

    private static final class Ctx {
        Source src;
        int sheet, row, col;
    }

    /** Fórmula lista para calcular. */
    static final class Compiled {
        private final Node node;

        private Compiled(Node n) {
            node = n;
        }

        Object eval(Source src, int sheet, int row, int col) {
            Ctx x = new Ctx();
            x.src = src;
            x.sheet = sheet;
            x.row = row;
            x.col = col;
            try {
                Object v = scalar(x, node.eval(x));
                return v == null ? (Object) 0.0 : v;
            } catch (Fail e) {
                return e.err;
            }
        }
    }

    /** Lanza Unsupported si no se entiende. */
    static Compiled compile(String f) {
        List<Tok> l = new ArrayList<>();
        for (Tok t : lex(f, false)) if (t.type != SPACE) l.add(t);
        Parser p = new Parser(l);
        Node n = p.compare();
        if (p.i != l.size()) throw new Unsupported("sobra texto");
        return new Compiled(n);
    }

    private static final class Parser {
        final List<Tok> l;
        int i;

        Parser(List<Tok> l) {
            this.l = l;
        }

        boolean op(String s) {
            if (i < l.size() && l.get(i).type == OP && l.get(i).s.equals(s)) {
                i++;
                return true;
            }
            return false;
        }

        Node compare() {
            Node a = concat();
            while (true) {
                String o = null;
                for (String s : new String[]{"=", "<>", "<=", ">=", "<", ">"}) {
                    if (op(s)) {
                        o = s;
                        break;
                    }
                }
                if (o == null) return a;
                final Node x = a, y = concat();
                final String q = o;
                a = c -> {
                    int k = cmp(scalar(c, x.eval(c)), scalar(c, y.eval(c)));
                    switch (q) {
                        case "=": return k == 0;
                        case "<>": return k != 0;
                        case "<=": return k <= 0;
                        case ">=": return k >= 0;
                        case "<": return k < 0;
                        default: return k > 0;
                    }
                };
            }
        }

        Node concat() {
            Node a = add();
            while (op("&")) {
                final Node x = a, y = add();
                a = c -> str(scalar(c, x.eval(c))) + str(scalar(c, y.eval(c)));
            }
            return a;
        }

        Node add() {
            Node a = mul();
            while (true) {
                if (op("+")) {
                    final Node x = a, y = mul();
                    a = c -> num(scalar(c, x.eval(c))) + num(scalar(c, y.eval(c)));
                } else if (op("-")) {
                    final Node x = a, y = mul();
                    a = c -> minus(num(scalar(c, x.eval(c))), num(scalar(c, y.eval(c))));
                } else {
                    return a;
                }
            }
        }

        Node mul() {
            Node a = pow();
            while (true) {
                if (op("*")) {
                    final Node x = a, y = pow();
                    a = c -> num(scalar(c, x.eval(c))) * num(scalar(c, y.eval(c)));
                } else if (op("/")) {
                    final Node x = a, y = pow();
                    a = c -> {
                        double n = num(scalar(c, x.eval(c))), d = num(scalar(c, y.eval(c)));
                        if (d == 0) throw new Fail(DIV0);
                        return n / d;
                    };
                } else {
                    return a;
                }
            }
        }

        Node pow() {
            Node a = unary();
            while (op("^")) {
                final Node x = a, y = unary();
                a = c -> check(Math.pow(num(scalar(c, x.eval(c))), num(scalar(c, y.eval(c)))));
            }
            return a;
        }

        Node unary() {
            if (op("-")) {
                final Node x = unary();
                return c -> 0.0 - num(scalar(c, x.eval(c)));
            }
            if (op("+")) return unary();
            Node a = primary();
            while (op("%")) {
                final Node x = a;
                a = c -> num(scalar(c, x.eval(c))) / 100.0;
            }
            return a;
        }

        Node primary() {
            if (i >= l.size()) throw new Unsupported("incompleta");
            Tok t = l.get(i++);
            switch (t.type) {
                case NUM_T: {
                    final double d = Double.parseDouble(t.s);
                    return c -> d;
                }
                case STR: {
                    final String s = t.s.substring(1, Math.max(1, t.s.length() - 1)).replace("\"\"", "\"");
                    return c -> s;
                }
                case ERR_T: {
                    final Err e = new Err(t.s);
                    return c -> {
                        throw new Fail(e);
                    };
                }
                case OPEN: {
                    Node n = compare();
                    close();
                    return n;
                }
                case FUNC:
                    return func(t.s);
                case WORD:
                    if (t.s.equalsIgnoreCase("TRUE")) return c -> true;
                    if (t.s.equalsIgnoreCase("FALSE")) return c -> false;
                    if (isColRange(l, i - 1)) return area(null, t);
                    throw new Unsupported("nombre " + t.s);
                case REF_T:
                    return area(null, t);
                case SHEET: {
                    if (i >= l.size()) throw new Unsupported("hoja");
                    return area(unquote(t.s), l.get(i++));
                }
                case OTHER:
                    if (t.s.matches("\\d+:\\d+")) return area(null, t);
                    throw new Unsupported(t.s);
                default:
                    throw new Unsupported(t.s);
            }
        }

        Node area(final String sheet, Tok t) {
            final int[] a = new int[4];
            if (t.type == REF_T) {
                int[] q = parseRef(t.s);
                a[0] = a[2] = q[0];
                a[1] = a[3] = q[1];
                if (i + 1 < l.size() && l.get(i).s.equals(":") && l.get(i + 1).type == REF_T) {
                    int[] z = parseRef(l.get(i + 1).s);
                    a[0] = Math.min(q[0], z[0]);
                    a[2] = Math.max(q[0], z[0]);
                    a[1] = Math.min(q[1], z[1]);
                    a[3] = Math.max(q[1], z[1]);
                    i += 2;
                }
            } else if (t.type == WORD && isColRange(l, i - 1)) {
                int x = colOnly(t.s), y = colOnly(l.get(i + 1).s);
                a[2] = 1048575;
                a[1] = Math.min(x, y);
                a[3] = Math.max(x, y);
                i += 2;
            } else if (t.type == OTHER && t.s.matches("\\d+:\\d+")) {
                String[] p = t.s.split(":");
                a[0] = Integer.parseInt(p[0]) - 1;
                a[2] = Integer.parseInt(p[1]) - 1;
                a[3] = 16383;
            } else {
                throw new Unsupported(t.s);
            }
            if (i < l.size() && l.get(i).s.equals(":")) throw new Unsupported("rango");
            return c -> {
                Area r = new Area();
                r.sheet = sheet == null ? c.sheet : c.src.sheet(sheet);
                if (r.sheet < 0) throw new Unsupported("hoja " + sheet);
                r.r1 = a[0];
                r.c1 = a[1];
                r.r2 = a[2];
                r.c2 = a[3];
                return r;
            };
        }

        void close() {
            if (i >= l.size() || l.get(i).type != CLOSE) throw new Unsupported("paréntesis");
            i++;
        }

        Node func(String name) {
            i++; // (
            final List<Node> a = new ArrayList<>();
            if (i < l.size() && l.get(i).type == CLOSE) {
                i++;
            } else {
                while (true) {
                    if (i < l.size() && (l.get(i).type == SEP || l.get(i).type == CLOSE)) a.add(c -> null);
                    else a.add(compare());
                    if (i < l.size() && l.get(i).type == SEP) {
                        i++;
                        continue;
                    }
                    close();
                    break;
                }
            }
            String k = name.toUpperCase(Locale.ROOT);
            if (k.startsWith("_XLFN.")) k = k.substring(6);
            if (!KNOWN.contains(k)) throw new Unsupported(k);
            final String fn = k;
            return c -> call(c, fn, a);
        }
    }

    /** Las que sabe calcular call(). */
    private static final Set<String> KNOWN = new HashSet<>();

    static {
        for (String[] n : NAMES) {
            if (n[0].equals("INDIRECT")) break;
            KNOWN.add(n[0]);
        }
        KNOWN.add("RANK.EQ");
        KNOWN.add("STDEV.S");
        KNOWN.add("T");
        KNOWN.add("N");
    }

    // ---- conversiones

    private static Object scalar(Ctx x, Object v) {
        if (v instanceof Area) {
            Area a = (Area) v;
            int r = a.r1, c = a.c1;
            if (a.r1 != a.r2 || a.c1 != a.c2) {
                // intersección con la fila o columna propia, como Excel clásico
                if (a.c1 == a.c2 && x.row >= a.r1 && x.row <= a.r2) r = x.row;
                else if (a.r1 == a.r2 && x.col >= a.c1 && x.col <= a.c2) c = x.col;
                else throw new Fail(VALUE);
            }
            v = x.src.value(a.sheet, r, c);
        }
        if (v instanceof Err) throw new Fail((Err) v);
        return v;
    }

    private static double check(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) throw new Fail(NUM);
        return d;
    }

    /** Resta que da 0 cuando solo queda el ruido de los decimales, igual que Excel. */
    private static double minus(double a, double b) {
        double d = a - b;
        return Math.abs(d) < Math.abs(a) * 1e-15 ? 0 : d;
    }

    static double num(Object v) {
        if (v == null) return 0;
        if (v instanceof Double) return (Double) v;
        if (v instanceof Boolean) return (Boolean) v ? 1 : 0;
        if (v instanceof Err) throw new Fail((Err) v);
        Double d = parseNum((String) v);
        if (d == null) throw new Fail(VALUE);
        return d;
    }

    /** Número escrito como texto, con coma o con punto decimal. */
    static Double parseNum(String s) {
        s = s.trim();
        if (s.isEmpty()) return null;
        boolean pct = s.endsWith("%");
        if (pct) s = s.substring(0, s.length() - 1).trim();
        if (s.matches("[-+]?\\d{1,3}(\\.\\d{3})+(,\\d+)?")) s = s.replace(".", "");
        if (!s.matches("[-+]?(\\d+([.,]\\d*)?|[.,]\\d+)([eE][-+]?\\d+)?")) return null;
        double d = Double.parseDouble(s.replace(',', '.'));
        return pct ? d / 100 : d;
    }

    static String str(Object v) {
        if (v == null) return "";
        if (v instanceof Double) return NumFmt.general((Double) v, 15);
        if (v instanceof Boolean) return (Boolean) v ? NumFmt.TRUE() : NumFmt.FALSE();
        return v.toString();
    }

    private static boolean bool(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof String) {
            String s = plain((String) v);
            if (s.equals("TRUE") || s.equals("VERDADERO")) return true;
            if (s.equals("FALSE") || s.equals("FALSO")) return false;
        }
        return num(v) != 0;
    }

    private static int rank(Object v) {
        return v instanceof Double ? 0 : v instanceof String ? 1 : 2;
    }

    static int cmp(Object a, Object b) {
        if (a == null) a = b instanceof String ? "" : b instanceof Boolean ? (Object) false : (Object) 0.0;
        if (b == null) b = a instanceof String ? "" : a instanceof Boolean ? (Object) false : (Object) 0.0;
        if (rank(a) != rank(b)) return rank(a) - rank(b);
        if (a instanceof Double) {
            double x = (Double) a, y = (Double) b;
            if (Math.abs(x - y) <= Math.abs(x) * 1e-15) return 0;
            return Double.compare(x, y);
        }
        if (a instanceof String) return ((String) a).compareToIgnoreCase((String) b);
        return Boolean.compare((Boolean) a, (Boolean) b);
    }

    private static Area trim(Ctx x, Area a) {
        Area b = new Area();
        b.sheet = a.sheet;
        b.r1 = a.r1;
        b.c1 = a.c1;
        b.r2 = Math.min(a.r2, x.src.lastRow(a.sheet));
        b.c2 = Math.min(a.c2, x.src.lastCol(a.sheet));
        return b;
    }

    private interface Each {
        void got(Object v, boolean fromCell);
    }

    private static void each(Ctx x, Object v, Each e) {
        if (v instanceof Area) {
            Area a = trim(x, (Area) v);
            for (int r = a.r1; r <= a.r2; r++) {
                for (int c = a.c1; c <= a.c2; c++) e.got(x.src.value(a.sheet, r, c), true);
            }
        } else {
            e.got(v, false);
        }
    }

    /** Los números de los argumentos: en rangos se saltan textos y vacías. */
    private static List<Double> nums(Ctx x, List<Node> a, int from) {
        final List<Double> out = new ArrayList<>();
        for (int i = from; i < a.size(); i++) {
            each(x, a.get(i).eval(x), (v, cell) -> {
                if (v instanceof Err) throw new Fail((Err) v);
                if (cell) {
                    if (v instanceof Double) out.add((Double) v);
                } else {
                    out.add(num(v));
                }
            });
        }
        return out;
    }

    private static Area area(Ctx x, Node n) {
        Object v = n.eval(x);
        if (!(v instanceof Area)) throw new Unsupported("se esperaba un rango");
        return (Area) v;
    }

    /** ¿Cumple el valor un criterio como ">10", "pan*" o 5? */
    static boolean meets(Object v, Object crit) {
        if (crit instanceof String) {
            String s = (String) crit, op = "=";
            for (String o : new String[]{"<>", "<=", ">=", "=", "<", ">"}) {
                if (s.startsWith(o)) {
                    op = o;
                    s = s.substring(o.length());
                    break;
                }
            }
            Double d = parseNum(s);
            if (d != null) {
                Double w = v instanceof Double ? (Double) v
                        : v instanceof String && (op.equals("=") || op.equals("<>")) ? parseNum((String) v) : null;
                if (w == null) return op.equals("<>");
                int k = Double.compare(w, d);
                switch (op) {
                    case "=": return k == 0;
                    case "<>": return k != 0;
                    case "<": return k < 0;
                    case ">": return k > 0;
                    case "<=": return k <= 0;
                    default: return k >= 0;
                }
            }
            if (op.equals("=") || op.equals("<>")) {
                boolean m;
                if (s.isEmpty()) m = v == null || "".equals(v);
                else m = (v instanceof String || v instanceof Boolean) && wild(str(v), s);
                return m == op.equals("=");
            }
            if (!(v instanceof String)) return false;
            int k = ((String) v).compareToIgnoreCase(s);
            return op.equals("<") ? k < 0 : op.equals(">") ? k > 0 : op.equals("<=") ? k <= 0 : k >= 0;
        }
        if (crit == null) crit = 0.0;
        return v != null && rank(v) == rank(crit) && cmp(v, crit) == 0;
    }

    private static boolean wild(String v, String pat) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < pat.length(); i++) {
            char c = pat.charAt(i);
            if (c == '~' && i + 1 < pat.length()) re.append(java.util.regex.Pattern.quote("" + pat.charAt(++i)));
            else if (c == '*') re.append(".*");
            else if (c == '?') re.append('.');
            else re.append(java.util.regex.Pattern.quote("" + c));
        }
        return java.util.regex.Pattern.compile(re.toString(), java.util.regex.Pattern.CASE_INSENSITIVE
                | java.util.regex.Pattern.UNICODE_CASE | java.util.regex.Pattern.DOTALL).matcher(v).matches();
    }

    private static double round(double v, double digits, java.math.RoundingMode m) {
        if (Math.abs(digits) > 300) throw new Fail(NUM);
        // 15 cifras, para que 2,675 se redondee como lo ve la persona
        java.math.BigDecimal b = new java.math.BigDecimal(v).round(new java.math.MathContext(15));
        return b.setScale((int) digits, m).doubleValue();
    }

    // ---- fechas (número de serie de Excel)

    static double serial(int y, int m, int d) {
        GregorianCalendar g = new GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"));
        g.clear();
        g.set(y, m - 1, d);
        double s = Math.floor(g.getTimeInMillis() / 86400000.0) + 25569;
        return s < 61 ? s - 1 : s;
    }

    static Calendar date(double s) {
        GregorianCalendar g = new GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"));
        double days = s < 60 ? s + 1 : s;
        g.setTimeInMillis(Math.round((days - 25569) * 86400.0) * 1000L);
        return g;
    }

    private static double now() {
        Calendar c = Calendar.getInstance();
        return serial(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
                + (c.get(Calendar.HOUR_OF_DAY) * 3600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)) / 86400.0;
    }

    // ---- funciones

    private static Object call(final Ctx x, String fn, List<Node> a) {
        final int n = a.size();
        switch (fn) {
            case "SUM": {
                double s = 0;
                for (double d : nums(x, a, 0)) s += d;
                return s;
            }
            case "PRODUCT": {
                List<Double> l = nums(x, a, 0);
                double s = l.isEmpty() ? 0 : 1;
                for (double d : l) s *= d;
                return s;
            }
            case "AVERAGE":
                return mean(nums(x, a, 0));
            case "MIN":
            case "MAX": {
                List<Double> l = nums(x, a, 0);
                if (l.isEmpty()) return 0.0;
                return fn.equals("MIN") ? java.util.Collections.min(l) : java.util.Collections.max(l);
            }
            case "MEDIAN": {
                List<Double> l = sorted(nums(x, a, 0));
                if (l.isEmpty()) throw new Fail(NUM);
                int k = l.size();
                return k % 2 == 1 ? l.get(k / 2) : (Double) ((l.get(k / 2 - 1) + l.get(k / 2)) / 2);
            }
            case "STDEV":
            case "STDEV.S": {
                List<Double> l = nums(x, a, 0);
                if (l.size() < 2) throw new Fail(DIV0);
                double m = mean(l), s = 0;
                for (double d : l) s += (d - m) * (d - m);
                return Math.sqrt(s / (l.size() - 1));
            }
            case "LARGE":
            case "SMALL": {
                need(n, 2);
                List<Double> l = sorted(nums(x, a.subList(0, 1), 0));
                int k = (int) numAt(x, a, 1);
                if (k < 1 || k > l.size()) throw new Fail(NUM);
                return fn.equals("SMALL") ? l.get(k - 1) : l.get(l.size() - k);
            }
            case "RANK":
            case "RANK.EQ": {
                need(n, 2);
                double v = numAt(x, a, 0);
                boolean asc = n > 2 && numAt(x, a, 2) != 0, found = false;
                int k = 1;
                for (double d : nums(x, a.subList(1, 2), 0)) {
                    if (d == v) found = true;
                    if (asc ? d < v : d > v) k++;
                }
                if (!found) throw new Fail(NA);
                return (double) k;
            }
            case "COUNT":
            case "COUNTA":
            case "COUNTBLANK": {
                final int[] k = new int[1];
                for (Node q : a) {
                    each(x, q.eval(x), (v, cell) -> {
                        if (fn.equals("COUNT")) {
                            if (v instanceof Double || (!cell && v instanceof String && parseNum((String) v) != null)) k[0]++;
                        } else if (fn.equals("COUNTA")) {
                            if (v != null) k[0]++;
                        } else if (v != null && !"".equals(v)) {
                            k[0]++;
                        }
                    });
                }
                if (fn.equals("COUNTBLANK")) {
                    Area r = area(x, a.get(0));
                    return (double) ((long) (r.r2 - r.r1 + 1) * (r.c2 - r.c1 + 1) - k[0]);
                }
                return (double) k[0];
            }
            case "SUBTOTAL": {
                need(n, 2);
                String[] f = {"AVERAGE", "COUNT", "COUNTA", "MAX", "MIN", "PRODUCT", "STDEV", "", "SUM"};
                int k = (int) numAt(x, a, 0);
                if (k > 100) k -= 100;
                if (k < 1 || k > 9 || f[k - 1].isEmpty()) throw new Unsupported("SUBTOTAL");
                return call(x, f[k - 1], a.subList(1, n));
            }
            case "IF":
                need(n, 1);
                if (bool(at(x, a, 0))) return n > 1 ? orZero(a.get(1).eval(x)) : (Object) true;
                return n > 2 ? orZero(a.get(2).eval(x)) : (Object) false;
            case "IFERROR":
                need(n, 1);
                try {
                    return orZero(at(x, a, 0));
                } catch (Fail e) {
                    return n > 1 ? at(x, a, 1) : (Object) 0.0;
                }
            case "ISERROR":
                need(n, 1);
                try {
                    at(x, a, 0);
                    return false;
                } catch (Fail e) {
                    return true;
                }
            case "AND":
            case "OR": {
                final boolean and = fn.equals("AND");
                final boolean[] r = {and};
                for (Node q : a) {
                    each(x, q.eval(x), (v, cell) -> {
                        if (v instanceof Err) throw new Fail((Err) v);
                        if (v == null || (cell && v instanceof String)) return;
                        if (bool(v) != and) r[0] = !and;
                    });
                }
                return r[0];
            }
            case "NOT":
                return !bool(at(x, a, 0));
            case "TRUE":
                return true;
            case "FALSE":
                return false;
            case "CHOOSE": {
                int k = (int) numAt(x, a, 0);
                if (k < 1 || k >= n) throw new Fail(VALUE);
                return a.get(k).eval(x);
            }
            case "ROUND":
            case "ROUNDUP":
            case "ROUNDDOWN":
            case "TRUNC":
                return round(numAt(x, a, 0), n > 1 ? numAt(x, a, 1) : 0, fn.equals("ROUND")
                        ? java.math.RoundingMode.HALF_UP : fn.equals("ROUNDUP")
                        ? java.math.RoundingMode.UP : java.math.RoundingMode.DOWN);
            case "INT":
                return Math.floor(numAt(x, a, 0));
            case "ABS":
                return Math.abs(numAt(x, a, 0));
            case "SQRT":
                return check(Math.sqrt(numAt(x, a, 0)));
            case "POWER":
                return check(Math.pow(numAt(x, a, 0), numAt(x, a, 1)));
            case "MOD": {
                double p = numAt(x, a, 0), q = numAt(x, a, 1);
                if (q == 0) throw new Fail(DIV0);
                return p - q * Math.floor(p / q);
            }
            case "PI":
                return Math.PI;
            case "SUMPRODUCT": {
                need(n, 1);
                List<Area> l = new ArrayList<>();
                for (Node q : a) l.add(area(x, q));
                Area f = l.get(0);
                int h = f.r2 - f.r1, w = f.c2 - f.c1;
                for (Area q : l) if (q.r2 - q.r1 != h || q.c2 - q.c1 != w) throw new Fail(VALUE);
                Area t = trim(x, f);
                double s = 0;
                for (int r = 0; r <= t.r2 - t.r1; r++) {
                    for (int c = 0; c <= t.c2 - t.c1; c++) {
                        double p = 1;
                        for (Area q : l) {
                            Object v = x.src.value(q.sheet, q.r1 + r, q.c1 + c);
                            if (v instanceof Err) throw new Fail((Err) v);
                            p *= v instanceof Double ? (Double) v : 0;
                        }
                        s += p;
                    }
                }
                return s;
            }
            case "SUMIF":
            case "AVERAGEIF": {
                need(n, 2);
                Area r = area(x, a.get(0));
                Object crit = at(x, a, 1);
                Area s = n > 2 ? area(x, a.get(2)) : r;
                return sumIf(x, s, new Area[]{r}, new Object[]{crit}, fn.equals("SUMIF") ? 0 : 1);
            }
            case "COUNTIF":
                need(n, 2);
                return sumIf(x, null, new Area[]{area(x, a.get(0))}, new Object[]{at(x, a, 1)}, 2);
            case "SUMIFS":
            case "COUNTIFS": {
                int from = fn.equals("SUMIFS") ? 1 : 0, k = (n - from) / 2;
                if (k < 1) throw new Fail(VALUE);
                Area[] r = new Area[k];
                Object[] crit = new Object[k];
                for (int i = 0; i < k; i++) {
                    r[i] = area(x, a.get(from + i * 2));
                    crit[i] = at(x, a, from + i * 2 + 1);
                }
                return sumIf(x, from == 1 ? area(x, a.get(0)) : null, r, crit, from == 1 ? 0 : 2);
            }
            case "VLOOKUP":
            case "HLOOKUP": {
                need(n, 3);
                boolean v = fn.equals("VLOOKUP");
                Object key = at(x, a, 0);
                Area t = area(x, a.get(1));
                int k = (int) numAt(x, a, 2) - 1;
                boolean approx = n < 4 || bool(at(x, a, 3));
                if (k < 0) throw new Fail(VALUE);
                if (k > (v ? t.c2 - t.c1 : t.r2 - t.r1)) throw new Fail(REF);
                int p = find(x, t, v, key, approx ? 1 : 0);
                if (p < 0) throw new Fail(NA);
                return orZero(v ? x.src.value(t.sheet, t.r1 + p, t.c1 + k) : x.src.value(t.sheet, t.r1 + k, t.c1 + p));
            }
            case "MATCH": {
                need(n, 2);
                Area t = area(x, a.get(1));
                int p = find(x, t, t.c1 == t.c2, at(x, a, 0), n > 2 ? (int) numAt(x, a, 2) : 1);
                if (p < 0) throw new Fail(NA);
                return p + 1.0;
            }
            case "INDEX": {
                need(n, 2);
                Area t = area(x, a.get(0));
                int r = (int) numAt(x, a, 1), c = n > 2 ? (int) numAt(x, a, 2) : 1;
                if (n == 2 && t.r1 == t.r2 && t.c1 != t.c2) {
                    c = r;
                    r = 1;
                }
                if (r < 1 || c < 1) throw new Unsupported("INDEX 0");
                if (r > t.r2 - t.r1 + 1 || c > t.c2 - t.c1 + 1) throw new Fail(REF);
                return orZero(x.src.value(t.sheet, t.r1 + r - 1, t.c1 + c - 1));
            }
            case "ROW":
                return (n == 0 ? x.row : area(x, a.get(0)).r1) + 1.0;
            case "COLUMN":
                return (n == 0 ? x.col : area(x, a.get(0)).c1) + 1.0;
            case "TODAY":
                return Math.floor(now());
            case "NOW":
                return now();
            case "DATE":
                need(n, 3);
                return serial((int) numAt(x, a, 0), (int) numAt(x, a, 1), (int) numAt(x, a, 2));
            case "DAY":
                return (double) date(numAt(x, a, 0)).get(Calendar.DAY_OF_MONTH);
            case "MONTH":
                return date(numAt(x, a, 0)).get(Calendar.MONTH) + 1.0;
            case "YEAR":
                return (double) date(numAt(x, a, 0)).get(Calendar.YEAR);
            case "HOUR":
                return (double) date(numAt(x, a, 0)).get(Calendar.HOUR_OF_DAY);
            case "MINUTE":
                return (double) date(numAt(x, a, 0)).get(Calendar.MINUTE);
            case "WEEKDAY": {
                int d = date(numAt(x, a, 0)).get(Calendar.DAY_OF_WEEK), t = n > 1 ? (int) numAt(x, a, 1) : 1;
                if (t == 1) return (double) d;
                if (t == 2) return (d + 5) % 7 + 1.0;
                if (t == 3) return (d + 5) % 7 + 0.0;
                throw new Unsupported("WEEKDAY");
            }
            case "EDATE":
            case "EOMONTH": {
                need(n, 2);
                Calendar c = date(numAt(x, a, 0));
                c.add(Calendar.MONTH, (int) numAt(x, a, 1));
                int d = fn.equals("EDATE") ? c.get(Calendar.DAY_OF_MONTH) : c.getActualMaximum(Calendar.DAY_OF_MONTH);
                return serial(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, d);
            }
            case "CONCATENATE":
            case "CONCAT": {
                final StringBuilder sb = new StringBuilder();
                for (Node q : a) {
                    each(x, fn.equals("CONCAT") ? q.eval(x) : scalar(x, q.eval(x)), (v, cell) -> {
                        if (v instanceof Err) throw new Fail((Err) v);
                        sb.append(str(v));
                    });
                }
                return sb.toString();
            }
            case "LEFT":
            case "RIGHT": {
                String s = str(at(x, a, 0));
                int k = n > 1 ? (int) numAt(x, a, 1) : 1;
                if (k < 0) throw new Fail(VALUE);
                k = Math.min(k, s.length());
                return fn.equals("LEFT") ? s.substring(0, k) : s.substring(s.length() - k);
            }
            case "MID": {
                need(n, 3);
                String s = str(at(x, a, 0));
                int f = (int) numAt(x, a, 1), k = (int) numAt(x, a, 2);
                if (f < 1 || k < 0) throw new Fail(VALUE);
                int b = Math.min(s.length(), f - 1);
                return s.substring(b, (int) Math.min(s.length(), (long) b + k));
            }
            case "LEN":
                return (double) str(at(x, a, 0)).length();
            case "UPPER":
                return str(at(x, a, 0)).toUpperCase();
            case "LOWER":
                return str(at(x, a, 0)).toLowerCase();
            case "PROPER": {
                StringBuilder sb = new StringBuilder();
                boolean start = true;
                for (char c : str(at(x, a, 0)).toCharArray()) {
                    sb.append(start ? Character.toUpperCase(c) : Character.toLowerCase(c));
                    start = !Character.isLetter(c);
                }
                return sb.toString();
            }
            case "TRIM":
                return str(at(x, a, 0)).trim().replaceAll(" +", " ");
            case "FIND":
            case "SEARCH": {
                need(n, 2);
                String q = str(at(x, a, 0)), s = str(at(x, a, 1));
                int from = n > 2 ? (int) numAt(x, a, 2) - 1 : 0;
                if (fn.equals("SEARCH")) {
                    if (q.contains("*") || q.contains("?")) throw new Unsupported("comodines");
                    q = q.toLowerCase();
                    s = s.toLowerCase();
                }
                int p = from < 0 ? -1 : s.indexOf(q, from);
                if (p < 0) throw new Fail(VALUE);
                return p + 1.0;
            }
            case "SUBSTITUTE": {
                need(n, 3);
                String s = str(at(x, a, 0)), q = str(at(x, a, 1)), w = str(at(x, a, 2));
                if (q.isEmpty()) return s;
                if (n < 4) return s.replace(q, w);
                int k = (int) numAt(x, a, 3), p = -1;
                while (k-- > 0) if ((p = s.indexOf(q, p + 1)) < 0) return s;
                return p < 0 ? s : s.substring(0, p) + w + s.substring(p + q.length());
            }
            case "VALUE":
                return numAt(x, a, 0);
            case "TEXT": {
                need(n, 2);
                Object v = at(x, a, 0);
                if (v instanceof String && parseNum((String) v) == null) return v;
                return NumFmt.format(num(v), str(at(x, a, 1)).replace("aaaa", "yyyy"));
            }
            case "ISBLANK": {
                Object v = a.get(0).eval(x);
                if (v instanceof Area) v = x.src.value(((Area) v).sheet, ((Area) v).r1, ((Area) v).c1);
                return v == null;
            }
            case "ISNUMBER":
            case "ISTEXT":
                try {
                    Object v = at(x, a, 0);
                    return fn.equals("ISTEXT") ? v instanceof String : v instanceof Double;
                } catch (Fail e) {
                    return false;
                }
            case "T": {
                Object v = at(x, a, 0);
                return v instanceof String ? v : "";
            }
            case "N": {
                Object v = at(x, a, 0);
                return v instanceof String ? (Object) 0.0 : (Object) num(v);
            }
            default:
                throw new Unsupported(fn);
        }
    }

    private static void need(int n, int min) {
        if (n < min) throw new Fail(VALUE);
    }

    private static Object orZero(Object v) {
        return v == null ? (Object) 0.0 : v;
    }

    private static Object at(Ctx x, List<Node> a, int i) {
        if (i >= a.size()) throw new Fail(VALUE);
        return scalar(x, a.get(i).eval(x));
    }

    private static double numAt(Ctx x, List<Node> a, int i) {
        return num(at(x, a, i));
    }

    private static double mean(List<Double> l) {
        if (l.isEmpty()) throw new Fail(DIV0);
        double s = 0;
        for (double d : l) s += d;
        return s / l.size();
    }

    private static List<Double> sorted(List<Double> l) {
        java.util.Collections.sort(l);
        return l;
    }

    /** what: 0 suma, 1 media, 2 cuenta. */
    private static double sumIf(Ctx x, Area sum, Area[] r, Object[] crit, int what) {
        Area f = r[0];
        for (Area q : r) if (q.r2 - q.r1 != f.r2 - f.r1 || q.c2 - q.c1 != f.c2 - f.c1) throw new Fail(VALUE);
        int h = 0, w = 0;
        for (Area q : r) {
            Area t = trim(x, q);
            h = Math.max(h, t.r2 - t.r1);
            w = Math.max(w, t.c2 - t.c1);
        }
        double s = 0;
        int k = 0;
        for (int i = 0; i <= h; i++) {
            for (int j = 0; j <= w; j++) {
                boolean ok = true;
                for (int q = 0; q < r.length && ok; q++) {
                    ok = meets(x.src.value(r[q].sheet, r[q].r1 + i, r[q].c1 + j), crit[q]);
                }
                if (!ok) continue;
                if (what == 2) {
                    k++;
                    continue;
                }
                Object v = x.src.value(sum.sheet, sum.r1 + i, sum.c1 + j);
                if (v instanceof Err) throw new Fail((Err) v);
                if (v instanceof Double) {
                    s += (Double) v;
                    k++;
                }
            }
        }
        if (what == 2) return k;
        if (what == 0) return s;
        if (k == 0) throw new Fail(DIV0);
        return s / k;
    }

    /** Posición en la primera columna (o fila). mode: 0 exacta, 1 la mayor que no se pasa, -1 al revés. */
    private static int find(Ctx x, Area t, boolean down, Object key, int mode) {
        Area b = trim(x, t);
        int len = down ? b.r2 - b.r1 : b.c2 - b.c1, best = -1;
        for (int i = 0; i <= len; i++) {
            Object v = down ? x.src.value(t.sheet, t.r1 + i, t.c1) : x.src.value(t.sheet, t.r1, t.c1 + i);
            if (v == null || v instanceof Err || (key != null && rank(v) != rank(key))) continue;
            if (mode == 0) {
                if (key instanceof String ? wild(str(v), (String) key) : cmp(v, key) == 0) return i;
            } else {
                int k = cmp(v, key);
                if (mode > 0 ? k <= 0 : k >= 0) best = i;
                else break;
            }
        }
        return best;
    }
}
