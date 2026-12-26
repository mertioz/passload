"""Keep the launcher used by installations from Passload 1.7.4 working."""
from pathlib import Path
import os
import sys

engine = str(Path(__file__).with_name("passload"))
os.execv(engine, [engine, "--desktop", *sys.argv[1:]])
