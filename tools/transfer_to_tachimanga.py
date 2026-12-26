import asyncio
import os
from pathlib import Path

os.add_dll_directory(os.environ["PYMOBILEDEVICE3_DLL_DIR"])

from pymobiledevice3.lockdown import create_using_usbmux
from pymobiledevice3.services.house_arrest import HouseArrestService
from pymobiledevice3.services.installation_proxy import InstallationProxyService

artifact_value = os.environ.get("MANGAFIRE_ARTIFACT") or os.environ.get("MANGAFIRE_JAR")
if not artifact_value:
    raise RuntimeError("Set MANGAFIRE_ARTIFACT to the extension package to transfer.")
ARTIFACT = Path(artifact_value)
# House Arrest is rooted at the app container, so use the explicit Documents
# path when writing through AFC. A bare filename targets the read-only root.
TARGET = "/Documents/" + os.environ.get("MANGAFIRE_TARGET", ARTIFACT.name)


async def main():
    async with await create_using_usbmux(
        connection_type="USB",
        autopair=True,
        label="Tachimanga extension transfer",
    ) as lockdown:
        print("device:", lockdown.udid)
        apps = await InstallationProxyService(lockdown=lockdown).get_apps(
            application_type="User",
        )
        candidates = [
            (
                bundle_id,
                info.get("CFBundleDisplayName") or info.get("CFBundleName"),
            )
            for bundle_id, info in apps.items()
            if "Tachimanga"
            in str(info.get("CFBundleDisplayName") or info.get("CFBundleName") or "")
        ]
        print("Tachimanga apps:", candidates)
        if not candidates:
            raise RuntimeError("Tachimanga was not found in the iPhone app list.")
        bundle_id = candidates[0][0]
        async with await HouseArrestService.create(
            lockdown,
            bundle_id,
            documents_only=True,
        ) as service:
            entries = None
            for path in ("/Documents", "", "/"):
                try:
                    entries = await service.listdir(path)
                    print("documents before:", path, entries)
                    break
                except Exception as error:
                    print("list failed:", path, type(error).__name__, error)
            if entries is None:
                raise RuntimeError("Could not list Tachimanga's File Sharing folder.")
            await service.push(str(ARTIFACT), TARGET)
            entries = await service.listdir(path)
            print("documents after:", entries)
            if TARGET.rsplit("/", 1)[-1] not in entries:
                raise RuntimeError("The transferred JAR was not listed after upload.")
            print("transfer verified:", TARGET)


asyncio.run(main())
