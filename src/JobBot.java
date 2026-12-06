import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;

public class JobBot {
    static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    static final String[] REQUIRED = {"werkstudent", "werkstudierende", "working student"};
    static final String[] TOPICS = {
            "\\bit\\b", "informatik", "informationssicherheit", "software", "\\bjava\\b", "python",
            "web", "backend", "frontend", "fullstack", "full-stack", "devops", "cloud",
            "data", "daten", "\\bki\\b", "\\bai\\b", "machine learning",
            "\\btest", "cyber", "it-security", "it-sicherheit", "entwickler"
    };
    static final String[] EXCLUDED = {"senior", "lead", "vertrieb", "marketing", "pflege", "verkauf"};
    static final int MAX_AGE_DAYS = 15;
    static final String[] ARBEITNOW_LOCATIONS = {"frankfurt", "darmstadt"};
    static final int ARBEITNOW_MAX_PAGES = 5;    // 300 ads per page

    public static void main(String[] args) throws Exception {
        String token = System.getenv("TELEGRAM_TOKEN");
        String chatId = System.getenv("TELEGRAM_CHAT_ID");
        if (token == null || chatId == null) {
            System.err.println("Please set TELEGRAM_TOKEN and TELEGRAM_CHAT_ID.");
            return;
        }

        String[] cities = {"Darmstadt", "Frankfurt am Main"};
        Map<String, JobPosting> postings = new LinkedHashMap<>();   // key = refNr -> no duplicates

        // Source 1: Bundesagentur fuer Arbeit
        for (String city : cities) {
            String response = search("Werkstudent", city);
            if (response.startsWith("API error")) {
                System.err.println(response);
            }
            List<JobPosting> parsed = parse(response);
            int matched = 0;
            for (JobPosting posting : parsed) {
                if (matchesFilter(posting)) {
                    postings.put(posting.refNr(), posting);
                    matched++;
                }
            }
            System.out.println(city + ": " + parsed.size() + " postings from API, " + matched + " matched the filter");
        }

        // Source 2: Arbeitnow
        try {
            int fromArbeitnow = 0;
            for (JobPosting posting : fetchArbeitnow()) {
                if (matchesFilter(posting)) {
                    postings.put(posting.refNr(), posting);
                    fromArbeitnow++;
                }
            }
            System.out.println("Arbeitnow: " + fromArbeitnow + " matched the filter");
        } catch (Exception e) {
            System.err.println("Arbeitnow failed: " + e.getMessage());   // other sources keep working
        }

        // seen.txt remembers which postings we already sent
        Path seenFile = Paths.get("seen.txt");
        Set<String> seen = new HashSet<>();
        if (Files.exists(seenFile)) {
            seen.addAll(Files.readAllLines(seenFile, StandardCharsets.UTF_8));
        }

        int sent = 0;
        for (JobPosting posting : postings.values()) {
            if (seen.add(posting.refNr())) {   // true only if it was not in the set yet
                sendTelegram(token, chatId,
                        posting.title() + "\n" + posting.company() + " - " + posting.location() + "\n" + posting.link());
                sent++;
            }
        }

        Files.write(seenFile, seen, StandardCharsets.UTF_8);
        System.out.println(sent + " new postings sent (" + postings.size() + " matching in total).");
    }

    static String get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> response =
                HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            return "API error " + response.statusCode() + " " + response.body();
        }
        return response.body();
    }

    static List<JobPosting> fetchArbeitnow() throws Exception {
        List<JobPosting> result = new ArrayList<>();
        LocalDate cutoff = LocalDate.now().minusDays(MAX_AGE_DAYS);

        for (int page = 1; page <= ARBEITNOW_MAX_PAGES; page++) {
            String json = get("https://www.arbeitnow.com/api/job-board-api?page=" + page);
            if (json.startsWith("API error")) {
                System.err.println("Arbeitnow: " + json.substring(0, Math.min(200, json.length())));
                break;
            }

            LocalDate oldestOnPage = LocalDate.now();
            int total = 0;
            int local = 0;

            String[] chunks = json.split("\\{\"slug\":");     // one chunk per ad
            for (int i = 1; i < chunks.length; i++) {
                String chunk = "\"slug\":" + chunks[i];       // restore the key that split() removed
                total++;

                long created = numberValue(chunk, "created_at");
                LocalDate date = Instant.ofEpochSecond(created).atZone(ZoneId.of("Europe/Berlin")).toLocalDate();
                if (date.isBefore(oldestOnPage)) oldestOnPage = date;

                String location = stringValue(chunk, "location");
                String locationLower = location.toLowerCase();
                boolean inArea = false;
                for (String place : ARBEITNOW_LOCATIONS) {
                    if (locationLower.contains(place)) inArea = true;
                }
                if (!inArea) continue;
                local++;
                System.out.println("  Arbeitnow local: " + stringValue(chunk, "title") + " | " + location + " | " + tagsValue(chunk));

                result.add(new JobPosting(
                        "arbeitnow:" + stringValue(chunk, "slug"),
                        stringValue(chunk, "title"),
                        stringValue(chunk, "company_name"),
                        location,
                        tagsValue(chunk),
                        date.toString(),
                        stringValue(chunk, "url")));
            }
            System.out.println("Arbeitnow page " + page + ": " + total + " ads, " + local
                    + " in Frankfurt am Main/Darmstadt, oldest ad " + oldestOnPage);

            if (oldestOnPage.isBefore(cutoff)) break;   // older pages are not interesting
            Thread.sleep(1000);                         // be polite to the free API
        }
        return result;
    }

    // Reads a JSON text value without regex and decodes \u00fc, \/, \" etc.
    static String stringValue(String text, String key) {
        String marker = "\"" + key + "\":\"";
        int start = text.indexOf(marker);
        if (start < 0) return "-";
        StringBuilder sb = new StringBuilder();
        int i = start + marker.length();
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '"') break;                                  // end of the value
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == 'u' && i + 5 < text.length()) {       // e.g. \u00fc
                    sb.append((char) Integer.parseInt(text.substring(i + 2, i + 6), 16));
                    i += 6;
                    continue;
                }
                sb.append(next == 'n' ? ' ' : next);              // \/ -> /, \" -> ", \n -> space
                i += 2;
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    static long numberValue(String text, String key) {
        String marker = "\"" + key + "\":";
        int start = text.indexOf(marker);
        if (start < 0) return 0;
        int from = start + marker.length();
        int end = from;
        while (end < text.length() && Character.isDigit(text.charAt(end))) end++;
        return end == from ? 0 : Long.parseLong(text.substring(from, end));
    }

    static String tagsValue(String chunk) {
        int start = chunk.indexOf("\"tags\":[");
        if (start < 0) return "";
        int end = chunk.indexOf("]", start);
        if (end < 0) return "";
        return chunk.substring(start + 8, end).replace("\"", " ").replace(",", " ");
    }


    static void sendTelegram(String token, String chatId, String text) throws Exception {
        String body = "chat_id=" + encode(chatId) + "&text=" + encode(text);
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("https://api.telegram.org/bot" + token + "/sendMessage"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            System.err.println("Telegram error: " + response.body());
        }
    }

    static String search(String what, String where) throws Exception {
        String url = "https://rest.arbeitsagentur.de/jobboerse/jobsuche-service/pc/v6/jobs"
                + "?angebotsart=1"
                + "&was=" + encode(what)
                + "&wo=" + encode(where)
                + "&umkreis=25&size=50";


        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("X-API-Key", "jobboerse-jobsuche")
                .header("Accept", "application/json")
                .GET()
                .build();

        HttpResponse<String> response =
                HTTP.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (response.statusCode() != 200) {
            return "API error " + response.statusCode() + " " + response.body();
        }
        return response.body();
    }


    record JobPosting(String refNr, String title, String company, String location, String occupation, String published,
    String link) {
    }

    static List<JobPosting> parse(String json) {
        List<JobPosting> result = new ArrayList<>();
        // Every posting starts with "stellenangebotsart", so we cut the text into one chunk per posting.
        String[] chunks = json.split("\"stellenangebotsart\"");
        for (int i = 1; i < chunks.length; i++) {      // chunks[0] is the text before the first posting
            String chunk = chunks[i];
            result.add(new JobPosting(
                    firstValue(chunk, "referenznummer"),
                    firstValue(chunk, "stellenangebotsTitel"),
                    firstValue(chunk, "firma"),
                    firstValue(chunk, "ort"),
                    firstValue(chunk, "hauptberuf"),
                    firstValue(chunk, "datumErsteVeroeffentlichung"),
            "https://www.arbeitsagentur.de/jobsuche/jobdetail/" + firstValue(chunk, "referenznummer")));
        }
        return result;
    }
        static String firstValue (String text, String key) {
            Matcher matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(text);
            return matcher.find() ? matcher.group(1) : "-";
        }

    static boolean isRecent(JobPosting posting) {
        try {
            LocalDate published = LocalDate.parse(posting.published());   // format: 2026-11-26
            return !published.isBefore(LocalDate.now().minusDays(MAX_AGE_DAYS));
        } catch (Exception e) {
            return true;   // date missing or unreadable -> keep the posting rather than lose it
        }
    }





    static boolean matchesFilter(JobPosting posting) {
        if (!isRecent(posting)) return false;

        String title = posting.title().toLowerCase();

            boolean isWerkstudent = false;
            for (String word : REQUIRED) {
                if (title.contains(word)) isWerkstudent = true;
            }
            if (!isWerkstudent) return false;

            for (String word : EXCLUDED) {
                if (title.contains(word)) return false;
            }

            // Topics are checked in the title AND in the occupation (e.g. "Wirtschaftsinformatiker/in - IT-Systeme")
            String searchText = title + " " + posting.occupation().toLowerCase();
            for (String topic : TOPICS) {
                if (Pattern.compile(topic).matcher(searchText).find()) return true;
            }
            return false;
        }


        static String encode (String s){
            return URLEncoder.encode(s, StandardCharsets.UTF_8);
        }
    }

