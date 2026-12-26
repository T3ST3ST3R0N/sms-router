from pathlib import Path
from xml.etree import ElementTree
import sys

def strings(directory):
    root = ElementTree.parse(Path("app/src/main/res") / directory / "strings.xml")
    return {entry.attrib["name"] for entry in root.findall("string") if entry.text}

assert strings("values") == strings("values-fa"), "Missing translation"
if len(sys.argv) > 1:
    names = {path.name for path in Path(sys.argv[1]).rglob("*.png") if path.stat().st_size > 1000}
    expected = {f"{language}-{mode}-{name}Activity.png"
                for language in ("en", "fa") for mode in ("light", "dark")
                for name in ("Home", "Rules", "RuleEdit", "Group", "RuleTest", "Destinations",
                             "DestinationEdit", "Log", "Settings", "Setup", "Import")}
    expected |= {f"{language}-{mode}-{state}.png"
                 for language in ("en", "fa") for mode in ("light", "dark")
                 for state in ("FirstStart", "Working", "Phone-HomeActivity", "320-HomeActivity", "320-RuleEditActivity", "320-SetupActivity", "320-ImportActivity", "320-Paste", "320-Export")}
    expected |= {f"{language}-{mode}-{size}-Update{result}.png"
                 for language in ("en", "fa") for mode in ("light", "dark")
                 for size in ("Phone", "320") for result in ("Checking", "New", "Current", "Empty", "Error")}
    assert not expected - names, sorted(expected - names)
    print(f"Verified {len(expected)} screen captures")
