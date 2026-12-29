"""Find build tools for the checker and store verifier without installing anything."""

from pathlib import Path
import tempfile


def default_cache(root: Path) -> Path:
    current = root / "build/tool-cache"
    if current.exists():
        return current
    # Older checkouts prepared the JDK in Windows' temporary directory.
    # Keep those installations working until the next build or setup.
    previous = Path(tempfile.gettempdir()) / "tachimanga-mf-build"
    return previous if (previous / "jdk/bin/java.exe").is_file() else current
