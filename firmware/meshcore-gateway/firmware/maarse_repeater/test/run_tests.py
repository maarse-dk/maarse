#!/usr/bin/env python3
"""Compile and run the host-side ring buffer test (no radio needed).

Uses g++/clang++ when on PATH, otherwise the Visual Studio Build Tools (cl.exe via vcvars64.bat).
"""
import glob
import pathlib
import shutil
import subprocess
import sys
import tempfile

here = pathlib.Path(__file__).resolve().parent
src = str(here / "test_rings.cpp")
cc = shutil.which("g++") or shutil.which("clang++")

with tempfile.TemporaryDirectory() as d:
    exe = str(pathlib.Path(d) / "test_rings.exe")
    if cc:
        subprocess.check_call([cc, "-std=c++17", "-O1", "-pthread", src, "-o", exe])
    else:
        vcvars = glob.glob(r"C:\Program Files*\Microsoft Visual Studio\*\*\VC\Auxiliary\Build\vcvars64.bat")
        if not vcvars:
            print("no C++ compiler found (g++, clang++ or Visual Studio Build Tools)")
            sys.exit(2)
        cmd = f'"{vcvars[0]}" >nul && cl /nologo /std:c++17 /O1 /EHsc /Fo"{d}\\\\" /Fe"{exe}" "{src}"'
        subprocess.check_call(cmd, shell=True, cwd=d)
    sys.exit(subprocess.call([exe]))
