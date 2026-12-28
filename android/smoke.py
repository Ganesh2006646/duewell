"""Run a smoke check on a fresh Android emulator with adb on PATH."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = os.getenv("ADB", "adb")
PACKAGE = "app.duewell.ledger"

def adb(*args):
    return subprocess.check_output([ADB,*args],stderr=subprocess.STDOUT).decode("utf-8",errors="replace")

def hierarchy():
    adb("shell","uiautomator","dump","/sdcard/duewell-smoke.xml")
    return ET.fromstring(adb("exec-out","cat","/sdcard/duewell-smoke.xml"))

def point(node):
    x,y,right,bottom = map(int,re.findall(r"\d+",node.attrib["bounds"]))
    return str((x+right)//2),str((y+bottom)//2)

def tap(text):
    for _ in range(5):
        tree=hierarchy()
        for node in tree.iter("node"):
            if text == node.attrib.get("text") or (node.attrib.get("content-desc") or "").split(",",1)[0] == text:
                adb("shell","input","tap",*point(node))
                time.sleep(0.25)
                return
        root=next(tree.iter("node"))
        _,_,w,h=map(int,re.findall(r"\d+",root.attrib["bounds"]))
        adb("shell","input","swipe",str(w//2),str(int(h*.76)),str(w//2),str(int(h*.30)),"300")
    raise AssertionError("Control not found: "+text)

def expect(text):
    assert any(text in (n.attrib.get("text") or "") for n in hierarchy().iter("node")),text

def screen(path):
    Path(path).write_bytes(subprocess.check_output([ADB,"exec-out","screencap","-p"]))

def input_first(class_name,value):
    fields=[n for n in hierarchy().iter("node") if n.attrib.get("class")==class_name]
    assert fields,class_name
    adb("shell","input","tap",*point(fields[0]))
    adb("shell","input","text",value)
    adb("shell","input","keyevent","4")

def main():
    if len(sys.argv)!=2:
        sys.exit("Usage: python3 android/smoke.py path/to/Duewell-Demo.apk")
    print(adb("install","-r",sys.argv[1]).strip(),flush=True)
    adb("shell","am","start","-W","-a","android.intent.action.MAIN",
        "-c","android.intent.category.LAUNCHER","-n",PACKAGE+"/.Main")
    tap("Open demo")
    expect("Total outstanding")
    tap("Load sample loans")
    screen("dashboard.png")
    tap("Ledger")
    tap("Kiran Joseph")
    tap("Record repayment")
    input_first("android.widget.EditText","500")
    tap("Record")
    expect("₹500")
    expect("₹1,050")
    tap("Done")
    tap("Kiran Joseph")
    tap("Record repayment")
    tap("Use full remaining amount")
    tap("Record")
    expect("loan is settled")
    tap("Done")
    tap("Settings")
    tap("Preview test reminder")
    expect("Before due")
    tap("Done")
    tap("Dark mode")
    expect("Settings")
    screen("settings-dark.png")
    adb("shell","am","force-stop",PACKAGE)
    adb("shell","monkey","-p",PACKAGE,"-c","android.intent.category.LAUNCHER","1")
    tap("Ledger")
    tap("Kiran Joseph")
    expect("₹0 remaining")
    adb("shell","rm","-f","/sdcard/duewell-smoke.xml")
    print("Launcher, sample ledger, partial/full repayments, persistence, preview, and dark mode passed.",flush=True)

if __name__=="__main__":
    main()
