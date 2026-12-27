import eu.kanade.tachiyomi.extension.all.mangafireweb.EmbeddedKt;
import eu.kanade.tachiyomi.extension.all.mangafireweb.SiteBrowserKt;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Export the actual WebView scripts from the compiled extension for browser tests. */
public final class ExportProbe {
    public static void main(String[] args) throws Exception {
        boolean baseline = args.length == 1 && args[0].equals("baseline-1.6.8");
        String original = Files.readString(Paths.get("web/ResponsiveImages.js"), StandardCharsets.UTF_8) + "\n" +
                Files.readString(Paths.get("web/PageWindow.js"), StandardCharsets.UTF_8) + "\n" +
                Files.readString(Paths.get("web/MangaFire.js"), StandardCharsets.UTF_8);
        if (!baseline && !EmbeddedKt.MANGA_FIRE_SCRIPT.equals(original)) throw new AssertionError("Embedded parser mismatch");
        JSONObject options = new JSONObject().put("action", "series").put("chapters", true)
            .put("language", "English").put("flag", "gb");
        JSONObject scripts = new JSONObject()
            .put("start", SiteBrowserKt.runningScript(options))
            .put("options", options.toString())
            .put("initialDelay", baseline ? 300L : SiteBrowserKt.class.getField("INITIAL_DELAY").getLong(null))
            .put("next", SiteBrowserKt.NEXT_STEP);
        String output = baseline ? "build/v168-scripts.json" : "build/webview-test.json";
        Files.write(Paths.get(output), scripts.toString().getBytes(StandardCharsets.UTF_8));
        if (!baseline) System.out.println("Embedded WebView code matches the source (" + original.length() + " characters).");
    }
}
