import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

/** Use the store's compiled readers. This process has no network or publication duties. */
public final class PackageProbe {
    private static JSONObject read(JSONObject request) throws ReflectiveOperationException {
        String slug = request.getString("slug");
        String pkg = "eu.kanade.tachiyomi.extension." + switch (slug) {
            case "mangafireweb" -> "all.";
            case "comixweb", "toongodweb", "mangadistrictweb", "mangadistrictmergeweb" -> "en.";
            default -> throw new IllegalArgumentException();
        } + slug + ".";
        JSONObject options = request.getJSONObject("options");
        if (request.has("html")) {
            // Both District packages use this parser by default. Give each the
            // same public document, without saving a copy or opening a WebView.
            String path = options.getString("path");
            Document doc = Jsoup.parse(request.getString("html"), "https://mangadistrict.com" + path);
            try {
                return (JSONObject) Class.forName(pkg + "DistrictKt")
                    .getMethod("parseDistrict", Document.class, String.class, JSONObject.class)
                    .invoke(null, doc, path, options);
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof IOException problem) {
                    return new JSONObject().put("state", "error").put("message", problem.getMessage());
                }
                throw e;
            }
        }
        Class<?> browser = Class.forName(pkg + "SiteBrowserKt");
        Object start = browser.getMethod("runningScript", JSONObject.class).invoke(null, options);
        Object next = slug.equals("mangafireweb") ? browser.getField("NEXT_STEP").get(null)
            : browser.getMethod("access$getNEXT_STEP$p").invoke(null);
        return new JSONObject().put("start", start).put("next", next);
    }

    public static void main(String[] args) throws IOException {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = input.readLine()) != null;) {
            try {
                System.out.println(read(new JSONObject(line)));
            } catch (Exception | LinkageError e) {
                // Never send document contents or exception messages to a report.
                System.out.println(new JSONObject().put("failure", e.getClass().getSimpleName()));
            }
        }
    }
}
