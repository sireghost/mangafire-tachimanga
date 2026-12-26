import eu.kanade.tachiyomi.extension.all.mangafireweb.EmbeddedKt;
import eu.kanade.tachiyomi.extension.all.mangafireweb.SiteBrowserKt;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Export the actual WebView scripts from the compiled extension for browser tests. */
public final class ExportProbe {
    public static void main(String[] args) throws Exception {
        String original = new String(Files.readAllBytes(Paths.get("web/MangaFire.js")), StandardCharsets.UTF_8);
        if (!EmbeddedKt.MANGA_FIRE_SCRIPT.equals(original)) throw new AssertionError("Embedded parser mismatch");
        JSONObject options = new JSONObject().put("action", "series").put("chapters", true)
            .put("language", "English").put("flag", "gb");
        JSONObject scripts = new JSONObject()
            .put("start", SiteBrowserKt.runningScript(options))
            .put("options", options.toString())
            .put("next", SiteBrowserKt.NEXT_STEP);
        Files.write(Paths.get("build/webview-test.json"), scripts.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("Embedded WebView code matches the source (" + original.length() + " characters).");
    }
}
