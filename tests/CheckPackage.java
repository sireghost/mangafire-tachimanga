import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.jar.JarFile;
import javax.xml.parsers.DocumentBuilderFactory;
import net.dongliu.apk.parser.ApkFile;
import org.w3c.dom.Element;

/** Reproduce the package checks made by Tachimanga before source class loading. */
public final class CheckPackage {
    private static void require(boolean actual, String message) {
        if (!actual) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        for (String file : args) {
            try (JarFile jar = new JarFile(file, true)) {
                boolean isJar = file.endsWith(".jar");
                byte[] manifest;
                if (isJar) {
                    // A JAR is parsed directly. Decoding it as an APK first would
                    // hide the "Content is not allowed in prolog" regression.
                    try (var in = jar.getInputStream(jar.getJarEntry("AndroidManifest.xml"))) {
                        manifest = in.readAllBytes();
                    }
                } else {
                    try (ApkFile apk = new ApkFile(file)) {
                        manifest = apk.getManifestXml().getBytes(StandardCharsets.UTF_8);
                        var icons = apk.getIconFiles();
                        require(icons.size() == 5 && icons.stream().allMatch(icon -> icon.getData().length > 100), "APK icons");
                        require(apk.getApkMeta().getLabel().startsWith("Tachiyomi: "), "APK label");
                    }
                }
                var factory = DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                var xml = factory.newDocumentBuilder().parse(new ByteArrayInputStream(manifest));
                var root = xml.getDocumentElement();
                String pkg = root.getAttribute("package");
                String module = pkg.substring(pkg.lastIndexOf('.') + 1);
                String title = switch (module) {
                    case "mangafireweb" -> "MangaFire Web";
                    case "mangadistrictweb" -> "MangaDistrict Web";
                    case "mangadistrictmergeweb" -> "MangaDistrict Merge";
                    case "toongodweb" -> "ToonGod Web";
                    case "comixweb" -> "Comix Web";
                    default -> throw new AssertionError("Unexpected module " + module);
                };
                boolean original = module.equals("mangafireweb");
                String code = (original ? "all." : "en.") + module;
                require(pkg.equals("eu.kanade.tachiyomi.extension." + code), "Package");
                String version = root.getAttribute("android:versionName");
                require(version.startsWith("1.6.") && Integer.parseInt(root.getAttribute("android:versionCode"))
                    == 106000 + Integer.parseInt(version.substring(4)), "Version code");
                var app = (Element) xml.getElementsByTagName("application").item(0);
                String label = app.getAttribute("android:label");
                require(label.equals("Tachiyomi: " + title), "Display name");
                var feature = (Element) xml.getElementsByTagName("uses-feature").item(0);
                require(feature.getAttribute("android:name").equals("tachiyomi.extension"), "Feature");
                var fields = xml.getElementsByTagName("meta-data");
                var meta = new HashMap<String, String>();
                for (int i = 0; i < fields.getLength(); i++) {
                    var tag = (Element) fields.item(i);
                    meta.put(tag.getAttribute("android:name"), tag.getAttribute("android:value"));
                }
                String entry = meta.get("tachiyomi.extension.class");
                require((pkg + (original ? ".MangaFireFactory" : ".WebFactory")).equals(entry), "Fully qualified entry point");
                require("1.6".equals(meta.get("tachiyomix.extensionLib")), "Extension API");
                require(title.equals(meta.get("tachiyomix.name")), "Name");
                require("1".equals(meta.get("tachiyomi.extension.nsfw")), "Legacy mixed content flag");
                require("1".equals(meta.get("tachiyomix.contentWarning")), "Mixed content warning");
                require(xml.getElementsByTagName("uses-permission").getLength() == 0, "Unexpected permission");
                long icons = jar.stream().filter(e -> e.getName().startsWith("res/mipmap-") &&
                    e.getName().endsWith("/ic_launcher.png") && e.getSize() > 100).count();
                require(icons == 5 && jar.getEntry("resources.arsc") != null, "Resources");
                if (isJar) {
                    require("@mipmap/ic_launcher".equals(app.getAttribute("android:icon")), "JAR icon");
                    require(jar.entries().nextElement().getName().equals("AndroidManifest.xml"), "JAR manifest must be first");
                    require(jar.getEntry("META-INF/main.kotlin_module") == null, "Development metadata in JAR");
                    String className = entry.replace('.', '/') + ".class";
                    require(jar.getEntry(className) != null, "Missing factory class");
                    require(jar.getEntry("classes.dex") == null, "Unexpected DEX in JVM archive");
                    for (var item : jar.stream().filter(e -> !e.isDirectory() && !e.getName().startsWith("META-INF/")).toList()) {
                        try (var in = jar.getInputStream(item)) { in.transferTo(java.io.OutputStream.nullOutputStream()); }
                        require(item.getCodeSigners() != null, "Unsigned entry " + item.getName());
                        if (item.getName().endsWith(".class")) {
                            require(item.getName().startsWith(pkg.replace('.', '/') + "/"), "Bundled host class");
                        }
                    }
                } else {
                    require(jar.getEntry("classes.dex") != null, "Missing DEX");
                }
                System.out.printf("%s %s has a valid %s manifest, entry point and %d icons.%n",
                    label, version, isJar ? "text JAR" : "binary APK", icons);
            }
        }
    }
}
