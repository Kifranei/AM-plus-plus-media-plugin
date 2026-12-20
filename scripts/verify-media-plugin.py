"""Check the actual DEX ZIP and reject module/SDK implementation copies."""
import argparse
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import re
import struct
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("archive", type=Path)
    args = parser.parse_args()
    spec = importlib.util.spec_from_file_location("host_dex", ROOT / "scripts/verify-host-profile.py")
    dex = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(dex)
    definitions = {}
    with zipfile.ZipFile(args.archive) as archive:
        names = archive.namelist()
        assert len(names) == len(set(names)), "Duplicate ZIP paths"
        assert {"plugin.json", "code.jar"} <= set(names)
        assert all(name in {"plugin.json", "code.jar"} or name.startswith("assets/") for name in names)
        manifest = json.loads(archive.read("plugin.json"))
        assert manifest["id"] == "dev.kifranei.ampp.media"
        source = json.loads((ROOT / "media-plugin/plugin.json").read_text(encoding="utf-8"))
        assert manifest["versionName"] == source["versionName"]
        assert manifest["versionCode"] == source["versionCode"]
        assert isinstance(manifest["versionName"], str) and manifest["versionName"]
        assert isinstance(manifest["versionCode"], int) and manifest["versionCode"] > 0
        assert args.archive.name == f"ampp-media-integrations-{manifest['versionName']}.zip", args.archive.name
        assert manifest["formatVersion"] == manifest["apiVersion"] == 1
        assert manifest["minAndroidApi"] == 28
        for asset in ("profiles.json", "ios-media-output.path", "ios-output-headphones.path",
                      "ios-output-speaker.png", "ios-output-airpods.png", "licenses/AppleMusicOutputIcons.txt", "licenses/LyricProvider.txt",
                      "licenses/AndroidLiquidGlass.txt", "licenses/AMpp-GPL-3.0.txt"):
            assert archive.getinfo("assets/" + asset).file_size > 0, asset
        index = json.loads(archive.read("assets/profiles.json"))
        shipped = [(item["versionName"], item["versionCode"], item["asset"]) for item in index["profiles"]]
        assert [code for _, code, _ in shipped] == [1606, 1607, 1609, 1611, 1613, 1614, 1622, 1626, 1629, 1631, 1635], shipped
        assert {n for n in names if n.startswith("assets/applemusic-")} == {"assets/" + asset for _, _, asset in shipped}
        for name, code, asset in shipped:
            profile = json.loads(archive.read("assets/" + asset))
            assert (profile["packageName"], profile["versionName"], profile["versionCode"]) == (index["packageName"], name, code), asset
            assert profile["verification"]["version_code"] == str(code), asset
            if "featureSupport" not in profile:
                for contract in ("more-action-click", "player-controller-create-view", "lyrics-install-method"):
                    assert contract in profile["indexed"]["methodContracts"], (asset, contract)
        with zipfile.ZipFile(io.BytesIO(archive.read("code.jar"))) as code:
            assert "classes.dex" in code.namelist()
            for name in code.namelist():
                assert re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name), name
                data = code.read(name)
                assert data[:8] in (b"dex\n038\0", b"dex\n039\0")
                assert struct.unpack_from("<I", data, 32)[0] == len(data)
                assert hashlib.sha1(data[32:]).digest() == data[12:32]
                assert zlib.adler32(data[12:]) == struct.unpack_from("<I", data, 8)[0]
                classes = dex.dex_classes(data)
                assert not definitions.keys() & classes.keys(), "Duplicate DEX definitions"
                definitions.update(classes)
                # Host com.kyant.backdrop drawBackdrop-<hash> is compiler-mangled and changes across AM++
                # builds: never call it directly. The bundled Miuix blur package legitimately references
                # its own top.yukonga.miuix.kmp.blur.drawBackdrop-<hash> methods, which ship together.
                MIUIX_INTERNAL = {"drawBackdrop-HHXKTYk", "drawBackdrop-iCOoat0"}
                for hit in re.finditer(rb"drawBackdrop-[A-Za-z0-9_]+", data):
                    name = hit.group().decode()
                    if name not in MIUIX_INTERNAL:
                        raise AssertionError("Direct call to mangled host drawBackdrop: " + name)
        entry = "L" + manifest["entryClass"].replace(".", "/") + ";"
        assert definitions[entry]["super"] == "Ldev/amenhancer/plugin/api/AmppPlugin;"
        assert "<init>()V" in definitions[entry]["methods"]
        assert "onLoad(Ldev/amenhancer/plugin/api/PluginContext;)V" in definitions[entry]["methods"]
        forbidden = ("Ldev/amenhancer/", "Lcom/apple/android/music/", "Lio/github/libxposed/",
                     "Lcom/kyant/backdrop/", "Landroidx/compose/")
        assert not any(name.startswith(forbidden) for name in definitions), "Private module, host or SDK code bundled"
        required = ("LyriconIntegration", "IosMediaControls", "CardSharingIntegration", "CardSharingFeature", "CardSharingDexResolver", "AudioQualityIntegration", "NativeShareImage", "NativeShareImageComposer", "SharedCardAction", "SharedCardKind", "PluginGlassHostView", "PlayerPageChromeIntegration", "PlayerMoreMenuIntegration", "NativePlayerMoreMenu", "IosPlayerMoreMenuView", "PlayerMenuLayout", "MenuSurfaceCleanup", "PlayerDialogsIntegration", "PlayerVolumeIntegration", "IosVolumeSliderView", "PlayerVolumeGeometry", "PlayerVolumeControls", "PlayerVolumeSpacing", "PlayerVolumeMotion", "PlayerVolumePosition", "PlayerVolumePlacement", "PlayerVolumeRegion", "PlayerVolumeSpace", "PlayerVolumeMinimum", "PlayerVolumeMeasurement", "PlayerVolumeSpaceTarget", "PlayerVolumeLayoutState", "PlayerVolumeHoldColumn", "PlayerVolumePanePreparation", "PlayerVolumeDrawSettlement", "IosVolumeIcons", "PlayerArtworkRecovery", "HostBackdropCompat", "PlayerBackgroundRecovery", "PlayerViewBootstrap", "ContentDownloadsIntegration", "ContentDownloadArtistAnchor", "ContentDownloadCapture", "ContentExportStorage", "MotionArtworkDownload", "MotionArtworkRemux", "PlayerContentDownloadsIntegration", "ProfileIndex", "ProfileEntry", "SystemLyricDeliveryIntegration", "MeizuTickerBridge", "SuperLyricBridge", "LyricGetterBridge", "LiveLyricIndexer", "LiveLyricLine", "LiveLyricWord", "LiveLyricSongMeta", "MonetIntegration", "MonetProfile", "MonetMode", "ResourceColorHooks", "LiveRecolor", "CoverMetadataSource", "CoverColorPipeline", "MonetCoverPalette", "MonetColors", "ColorRoleBook", "StatefulColors", "ArtworkSampler", "SeedStore", "MonetDiag")
        assert all("Ldev/kifranei/ampp/media/" + name + ";" in definitions for name in required)
        for name in ("BluetoothOutputName", "AudioOutputDeviceLabel", "AudioOutputLabelPlacement", "AudioOutputButtonVisibility", "IosDeviceOutputDrawable", "OutputDeviceIcon", "BluetoothOutputState",
                     "SystemAudioOutput", "AudioOutputRouting", "AudioOutputRoute", "AudioOutputKind", "AudioOutputState"):
            assert "Ldev/kifranei/ampp/media/" + name + ";" in definitions
        for asset, dimensions in (('ios-output-speaker.png', (46, 60)), ('ios-output-airpods.png', (62, 60))):
            png = archive.read('assets/' + asset)
            assert png[:8] == b'\x89PNG\r\n\x1a\n' and png[12:16] == b'IHDR'
            assert struct.unpack('>II', png[16:24]) == dimensions and png[25] == 6, f'Bad RGBA icon: {asset}'
        for asset, digest in (
            ('flamingo-volume-low.xml', 'bcc60e3a289bc33b885fedecb2d5fe2012cb2f11217bdb20cc420398eab86030'),
            ('flamingo-volume-high.xml', '7dc53beacaf4ff9edcf5341353bd428627fd0a61d32cf7370d225066e79eae9d'),
        ):
            assert hashlib.sha256(archive.read('assets/' + asset)).hexdigest() == digest, f'Changed Flamingo vector: {asset}'
        fields = definitions['Ldev/kifranei/ampp/media/MediaSettings;']['fields']
        for name in ('lyricon', 'iosControls', 'sharing', 'playerGlass', 'playerHandle', 'systemCorners', 'volumeBar', 'contentDownloads', 'meizuTicker', 'superLyric', 'lyricGetter'):
            assert fields.get(name) == 'Z', f'Missing boolean setting: {name}'
        assert fields.get('monetMode') == 'Ldev/kifranei/ampp/media/MonetMode;', 'Missing Monet mode setting'
        assert not {'lyricsSharing', 'qualityGlass', 'moreGlass', 'confirmationGlass', 'sleepGlass'} & fields.keys()
        assert 'Ldev/kifranei/ampp/media/MediaSettingsText;' in definitions
    print(f"PASS: SDK v1 media ZIP; {len(definitions)} DEX definitions; media settings; no private module/SDK copies")


if __name__ == "__main__":
    main()
