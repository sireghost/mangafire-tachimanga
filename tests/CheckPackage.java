import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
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
            try (ApkFile apk = new ApkFile(file); JarFile jar = new JarFile(file, true)) {
                var meta = apk.getApkMeta();
                require(meta.getPackageName().equals("eu.kanade.tachiyomi.extension.all.mangafireweb"), "Package");
                require(meta.getLabel().equals("Tachiyomi: MangaFire Web"), "Display name");
                String[] versionParts = meta.getVersionName().split("\\.");
                int minor = Integer.parseInt(versionParts[versionParts.length - 1]);
                require(meta.getVersionCode() == minor || meta.getVersionCode() == 106000 + minor,
                    "API and version code");
                require(meta.getUsesFeatures().stream().anyMatch(f -> f.getName().equals("tachiyomi.extension")), "Feature");
                var manifest = apk.getManifestXml();
                var factory = DocumentBuilderFactory.newInstance();
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                var xml = factory.newDocumentBuilder().parse(new ByteArrayInputStream(manifest.getBytes(StandardCharsets.UTF_8)));
                var fields = xml.getElementsByTagName("meta-data");
                String entry = "";
                for (int i = 0; i < fields.getLength(); i++) {
                    var tag = (Element) fields.item(i);
                    if ("tachiyomi.extension.class".equals(tag.getAttribute("android:name"))) {
                        entry = tag.getAttribute("android:value");
                    }
                }
                require(entry.equals(".MangaFireFactory"), "Entry point");
                require(xml.getElementsByTagName("uses-permission").getLength() == 0, "Unexpected permission");
                var iconFiles = apk.getIconFiles();
                int icons = iconFiles.size();
                require(icons == 5 && iconFiles.stream().allMatch(icon -> icon.getData().length > 100), "Icons");
                if (file.endsWith(".jar")) {
                    String className = (meta.getPackageName() + entry).replace('.', '/') + ".class";
                    require(jar.getEntry(className) != null, "Missing factory class");
                    require(jar.getEntry("classes.dex") == null, "Unexpected DEX in JVM archive");
                    for (var item : jar.stream().filter(e -> !e.isDirectory() && !e.getName().startsWith("META-INF/")).toList()) {
                        try (var in = jar.getInputStream(item)) { in.transferTo(java.io.OutputStream.nullOutputStream()); }
                        require(item.getCodeSigners() != null, "Unsigned entry " + item.getName());
                        if (item.getName().endsWith(".class")) {
                            require(item.getName().startsWith(meta.getPackageName().replace('.', '/') + "/"), "Bundled host class");
                        }
                    }
                } else {
                    require(jar.getEntry("classes.dex") != null, "Missing DEX");
                }
                System.out.printf("%s %s has a valid extension manifest, entry point and %d icons.%n",
                    meta.getLabel(), meta.getVersionName(), icons);
            }
        }
    }
}
