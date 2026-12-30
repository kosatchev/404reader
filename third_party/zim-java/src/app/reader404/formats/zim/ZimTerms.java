/* SPDX-License-Identifier: Apache-2.0 */
package app.reader404.formats.zim;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Word queries for Kiwix indexes. See UPSTREAM.txt for the Snowball algorithm descriptions. */
final class ZimTerms {
    // Keep internal apostrophes, decimal separators and suffixes like C++ and C#.
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+"
            + "(?:(?:'|(?<=\\p{N})[.,](?=\\p{N}))[\\p{L}\\p{N}]+)*+"
            + "(?:[+#]{1,3}(?![+#\\p{L}\\p{N}]))?");
    private static final Pattern NUMERIC_QUOTE = Pattern.compile("(?<=\\p{N})'(?=\\p{N})");
    private static final Pattern ACCENTS = Pattern.compile("\\p{M}+");
    private static final String RU = "аеиоуыэюя";
    private static final String EN = "aeiouy";

    private ZimTerms() {}

    /** Each distinct required stem maps to at most one alternative index key, or null. */
    static Map<String, String> words(String text, String language) throws ZimException {
        Map<String, String> terms = words(text, language, 9, true);
        if (terms.size() > 8) throw ZimException.limit("At most eight search terms");
        return terms;
    }

    static Set<String> titleWords(String title, String language) {
        return words(title.substring(0, Math.min(256, title.length())), language, 16, false).keySet();
    }

    private static Map<String, String> words(String text, String language, int limit, boolean alternatives) {
        // Open posting lists in a stable order before the page cache starts evicting blocks.
        Map<String, String> terms = alternatives ? new TreeMap<>() : new LinkedHashMap<>();
        Matcher words = tokens(Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC));
        while (terms.size() < limit && words.find()) {
            String original = words.group();
            String term = stem(original, language);
            if (!term.isEmpty()) terms.putIfAbsent(term, alternatives ? alternate(original, term, language) : null);
        }
        return terms;
    }

    /** Quote substitutions preserve offsets in the original NFC text. */
    static Matcher tokens(String text) {
        String normalized = text.replace('’', '\'').replace('ʼ', '\'');
        if (normalized.indexOf('\'') >= 0) normalized = NUMERIC_QUOTE.matcher(normalized).replaceAll(" ");
        return WORD.matcher(normalized);
    }

    private static boolean isRussian(String language) {
        return language.equals("rus") || language.equals("ru") || language.equals("=ru");
    }

    static String stem(String original, String language) {
        String term = fold(original);
        if (isRussian(language)) return russian(term);
        if (language.equals("eng") || language.equals("en") || language.equals("=en")) {
            return english(term.endsWith("'s") ? term.substring(0, term.length() - 2) : term);
        }
        return term;
    }

    static String alternate(String original, String term, String language) {
        if (term.indexOf('\'') >= 0) return term.replace('\'', 'ʼ');
        if (isRussian(language) && original.indexOf('й') >= 0) {
            // Folding й before stemming matches вводны. Also allow the shorter stem вводн.
            String stem = fold(russian(original.replace('ё', 'е')));
            if (!term.equals(stem)) return stem;
        }
        return null;
    }

    private static String fold(String word) {
        return ACCENTS.matcher(Normalizer.normalize(word, Normalizer.Form.NFD)).replaceAll("");
    }

    // First position after a vowel followed by a consonant, within the given region.
    private static int region(String word, String vowels, int start) {
        for (int i = start + 1; i < word.length(); i++) {
            if (vowels.indexOf(word.charAt(i - 1)) >= 0 && vowels.indexOf(word.charAt(i)) < 0) return i + 1;
        }
        return word.length();
    }

    private static final Pattern GERUND = ending("([иы]|(?<=[ая]))в(ши(сь)?)?");
    private static final Pattern REFLEXIVE = ending("с[яь]");
    private static final Pattern ADJECTIVE = ending("[еиыо]е|[иы]ми|[еиыо][йм]|[ео](го|му)|[иы]х|[ую]ю|[ая]я|[ое]ю");
    private static final Pattern PARTICIPLE = ending("[иы]вш|ующ|(?<=[ая])(ем|нн|вш|ющ|щ)");
    private static final Pattern VERB = ending("(?<=[ая])(ла|на|ете|йте|ли|й|л|ем|н|ло|но|ет|ют|ны|ть|ешь|нно)"
            + "|ила|ыла|ена|ейте|уйте|ите|или|ыли|ей|уй|ил|ыл|им|ым|ен|ило|ыло|ено|ят|ует|уют|ит|ыт|ены|ить|ыть|ишь|ую|ю");
    private static final Pattern NOUN = ending("а|ев|ов|ие|ье|е|иями|ями|ами|еи|ии|и|ией|ей|ой|ий|й|иям|ям|ием|ем|ам|ом|о|у|ах|иях|ях|ы|ь|ию|ью|ю|ия|ья|я");
    private static final Pattern SUPERLATIVE = ending("ейше?");

    private static Pattern ending(String alternatives) { return Pattern.compile("(?:" + alternatives + ")$"); }

    private static String russian(String word) {
        int rv = 0;
        while (rv < word.length() && RU.indexOf(word.charAt(rv)) < 0) rv++;
        if (rv + 1 >= word.length()) return word;
        rv++;
        int r2 = region(word, RU, region(word, RU, 0));
        String tail = word.substring(rv);
        Matcher gerund = GERUND.matcher(tail);
        if (gerund.find()) {
            tail = tail.substring(0, gerund.start());
        } else {
            tail = REFLEXIVE.matcher(tail).replaceFirst("");
            Matcher adjective = ADJECTIVE.matcher(tail);
            Matcher verb = VERB.matcher(tail);
            if (adjective.find()) tail = PARTICIPLE.matcher(tail.substring(0, adjective.start())).replaceFirst("");
            else if (verb.find()) tail = tail.substring(0, verb.start());
            else tail = NOUN.matcher(tail).replaceFirst("");
        }
        if (tail.endsWith("и")) tail = tail.substring(0, tail.length() - 1);
        int suffix = tail.endsWith("ость") ? 4 : tail.endsWith("ост") ? 3 : 0;
        if (suffix > 0 && rv + tail.length() - suffix >= r2) tail = tail.substring(0, tail.length() - suffix);
        tail = SUPERLATIVE.matcher(tail).replaceFirst("");
        if (tail.endsWith("нн") || tail.endsWith("ь")) tail = tail.substring(0, tail.length() - 1);
        return word.substring(0, rv) + tail;
    }

    private static final Pattern PLURAL = ending("sses|ies|ied|us|ss|s");
    private static final Pattern PAST = ending("eed(ly)?|ed(ly)?|ing(ly)?");
    private static final Pattern DOUBLE = ending("bb|dd|ff|gg|mm|nn|pp|rr|tt");
    private static final Pattern SECOND = ending("tional|enci|anci|abli|entli|izer|ization|ational|ation|ator|alism|aliti|alli"
            + "|fulness|ousli|ousness|iveness|iviti|biliti|bli|ogi|fulli|lessli|li");
    private static final Pattern THIRD = ending("tional|ational|alize|icate|iciti|ical|ful|ness|ative");
    private static final Pattern FOURTH = ending("al|ance|ence|er|ic|able|ible|ant|ement|ment|ent|ion|ism|ate|iti|ous|ive|ize");

    private static boolean vowel(char c) { return EN.indexOf(c) >= 0; }

    private static boolean hasVowel(String word, int end) {
        for (int i = 0; i < end; i++) if (vowel(word.charAt(i))) return true;
        return false;
    }

    private static boolean shortSyllable(String word) {
        int n = word.length();
        if (n < 2 || vowel(word.charAt(n - 1)) || !vowel(word.charAt(n - 2))) return false;
        return n == 2 || (!vowel(word.charAt(n - 3)) && "wxY".indexOf(word.charAt(n - 1)) < 0);
    }

    private static String english(String word) {
        if (word.length() <= 2) return word;
        switch (word) {
            case "skis": return "ski";
            case "skies": return "sky";
            case "dying": case "lying": case "tying": return word.charAt(0) + "ie";
            case "idly": return "idl";
            case "gently": return "gentl";
            case "ugly": return "ugli";
            case "early": return "earli";
            case "only": return "onli";
            case "singly": return "singl";
            case "sky": case "news": case "howe": case "atlas": case "cosmos": case "bias": case "andes": return word;
        }
        char[] chars = word.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            if (chars[i] == 'y' && (i == 0 || vowel(chars[i - 1]))) chars[i] = 'Y';
        }
        String w = new String(chars);
        int r1 = w.startsWith("gener") || w.startsWith("arsen") ? 5 : w.startsWith("commun") ? 6 : region(w, EN, 0);
        int r2 = region(w, EN, r1);
        Matcher plural = PLURAL.matcher(w);
        if (plural.find()) {
            int at = plural.start();
            w = switch (plural.group()) {
                case "sses" -> w.substring(0, at) + "ss";
                case "ies", "ied" -> w.substring(0, at) + (at > 1 ? "i" : "ie");
                case "s" -> hasVowel(w, at - 1) ? w.substring(0, at) : w;
                default -> w;
            };
        }
        switch (w) {
            case "inning": case "outing": case "canning": case "herring": case "earring":
            case "proceed": case "exceed": case "succeed": return w;
        }
        Matcher past = PAST.matcher(w);
        if (past.find()) {
            int at = past.start();
            if (past.group().startsWith("eed")) {
                if (at >= r1) w = w.substring(0, at) + "ee";
            } else if (hasVowel(w, at)) {
                w = w.substring(0, at);
                if (w.endsWith("at") || w.endsWith("bl") || w.endsWith("iz")) w += "e";
                else if (DOUBLE.matcher(w).find()) w = w.substring(0, at - 1);
                else if (at <= r1 && shortSyllable(w)) w += "e";
            }
        }
        if (w.length() > 2 && (w.endsWith("y") || w.endsWith("Y")) && !vowel(w.charAt(w.length() - 2))) {
            w = w.substring(0, w.length() - 1) + "i";
        }
        w = replace(w, SECOND, r1, r2);
        w = replace(w, THIRD, r1, r2);
        w = replace(w, FOURTH, r2, r2);
        int end = w.length() - 1;
        if (w.endsWith("e") && (end >= r2 || (end >= r1 && !shortSyllable(w.substring(0, end))))
                || w.endsWith("ll") && end >= r2) w = w.substring(0, end);
        return w.replace('Y', 'y');
    }

    private static String replace(String word, Pattern suffixes, int region, int r2) {
        Matcher suffix = suffixes.matcher(word);
        if (!suffix.find() || suffix.start() < region) return word;
        int at = suffix.start();
        String prefix = word.substring(0, at);
        char before = prefix.charAt(at - 1);
        if (suffixes == FOURTH) {
            return suffix.group().equals("ion") && before != 's' && before != 't' ? word : prefix;
        }
        return prefix + switch (suffix.group()) {
            case "tional" -> "tion";
            case "enci", "anci", "abli" -> suffix.group().substring(0, 3) + "e";
            case "entli" -> "ent";
            case "izer", "ization" -> "ize";
            case "ational", "ation", "ator" -> "ate";
            case "alism", "aliti", "alli", "alize" -> "al";
            case "fulness", "fulli" -> "ful";
            case "ousli", "ousness" -> "ous";
            case "iveness", "iviti" -> "ive";
            case "biliti", "bli" -> "ble";
            case "ogi" -> before == 'l' ? "og" : "ogi";
            case "lessli" -> "less";
            case "li" -> "cdeghkmnrt".indexOf(before) < 0 ? "li" : "";
            case "icate", "iciti", "ical" -> "ic";
            case "ative" -> at >= r2 ? "" : "ative";
            default -> "";
        };
    }
}
