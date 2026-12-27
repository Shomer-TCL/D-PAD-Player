"""Eight short tagged songs on the emulator, for the theme pictures."""
import pathlib, subprocess, time
here = pathlib.Path("/tmp/theme-fixtures"); here.mkdir(exist_ok=True)
def adb(*a): return subprocess.run(["adb", *a], check=True, timeout=240, capture_output=True, text=True).stdout
songs = [("Morning Road", "Ari Stone", "First Light", "Folk"), ("Blue Window", "Ari Stone", "First Light", "Folk"),
         ("Harvest Song", "Miriam Vale", "Fields", "Classical"), ("Quiet River", "Miriam Vale", "Fields", "Classical"),
         ("Lantern", "The Corner Trio", "Evening", "Jazz"), ("Old Stairs", "The Corner Trio", "Evening", "Jazz"),
         ("Paper Boats", "Dov Hill", "Small Songs", "Folk"), ("Winter Coat", "Dov Hill", "Small Songs", "Folk")]
adb("shell", "mkdir -p /sdcard/Music")
for i, (title, artist, album, genre) in enumerate(songs):
    f = here / f"song{i}.mp3"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", f"sine=frequency={220 + 40 * i}:duration=600",
                    "-b:a", "32k", "-metadata", f"title={title}", "-metadata", f"artist={artist}",
                    "-metadata", f"album={album}", "-metadata", f"genre={genre}", str(f)], check=True)
    adb("push", str(f), "/sdcard/Music/")
for _ in range(20):
    adb("shell", "content call --uri content://media --method scan_volume --arg external_primary")
    rows = adb("shell", "content query --uri content://media/external/audio/media --projection title:is_music")
    if rows.count("is_music=1") >= len(songs): break
    time.sleep(3)
print(rows)
