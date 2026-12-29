"""Lists the Sodium releases to try, per Minecraft version, as a GitHub Actions matrix."""
import json
import re
import urllib.parse
import urllib.request

# branch, Minecraft version, newest Sodium already allowed (None: no allow list), Java, Gradle
TARGETS = [
    ("main", "1.21.11", (0, 8, 15), "21", "9.4.0"),
    ("mc-26.1", "26.1.2", (0, 8, 11), "25", "9.5.1"),
    ("mc-26.2", "26.2", None, "25", "9.5.1"),
    ("mc-26.3", "26.3", None, "25", "9.6.0"),
    ("mc-26.4", "26.4", None, "25", "9.8.0"),
]


def releases(minecraft):
    query = urllib.parse.urlencode({"loaders": '["fabric"]', "game_versions": json.dumps([minecraft])})
    request = urllib.request.Request("https://api.modrinth.com/v2/project/sodium/version?" + query,
                                     headers={"User-Agent": "ItsDropper/VantaBoost CI"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


include = []
for ref, minecraft, allowed, java, gradle in TARGETS:
    newer = []
    for release in sorted(releases(minecraft), key=lambda r: r["date_published"], reverse=True):
        number = re.search(r"(\d+)\.(\d+)\.(\d+)", release["version_number"].replace(minecraft, ""))
        if number and (allowed is None or tuple(map(int, number.groups())) > allowed):
            newer.append(release)
    print(f"# {minecraft}: {[r['version_number'] for r in newer]}")
    # Stable releases players are likely to have, plus the newest of each older release line.
    stable = [r for r in newer if r["version_type"] == "release"]
    picked = stable[:3 if allowed else 1]
    if allowed:
        lines = {}
        for release in stable:
            lines.setdefault(re.search(r"(\d+\.\d+)\.\d+", release["version_number"].replace(minecraft, "")).group(1), release)
        picked += [r for r in lines.values() if r not in picked]
    for release in picked:
        include.append({"ref": ref, "minecraft": minecraft, "java": java, "gradle": gradle,
                        "id": release["id"], "sodium": release["version_number"],
                        "file": next((f for f in release["files"] if f["primary"]), release["files"][0])["url"]})
print("matrix=" + json.dumps({"include": include}))
