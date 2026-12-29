"""Whether a browser could read a JavaScript file. "node --check" only parses the text. The program is not run."""
import re
import subprocess

NODE = "/usr/bin/node"
MODULE = re.compile(r"^\s*(?:import\b[^(]|export\b)", re.M)


def script_error(text):
    """(line number, message) of the first line that cannot be read, or None. Modules are left out: they need a file name."""
    if MODULE.search(text):
        return None
    try:
        done = subprocess.run([NODE, "--check", "-"], input=text.encode(), stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, timeout=20, cwd="/", env={})
    except (OSError, subprocess.TimeoutExpired):
        return None  # no node on this computer: no statement
    if done.returncode == 0:
        return None
    shown = done.stderr.decode(errors="replace")
    line, name = re.search(r"^\[stdin\]:(\d+)", shown, re.M), re.search(r"^SyntaxError: (.{1,120})", shown, re.M)
    return (int(line[1]), name[1]) if line and name else None


def script_notes(submission):
    """One sentence for faculty for each uploaded script with an error."""
    notes = []
    for name, text in submission.texts.items():
        if name.lower().endswith(".js") and (error := script_error(text)):
            row = text.splitlines()[error[0] - 1].strip()[:100] if error[0] <= len(text.splitlines()) else ""
            notes.append(f"{name}: a browser cannot read line {error[0]} ({error[1]}), so nothing in this file works" + (f": {row}" if row else "") + ".")
    return notes
