"""Verify shipped phone profiles without running an emulator."""
from pathlib import Path
from xml.etree import ElementTree as ET

XML = Path(__file__).resolve().parents[2] / 'lawnchair/res/xml'


def attr(node, name, default=None):
    return next((v for k, v in node.attrib.items() if k.split('}')[-1] == name), default)


def validate(layout, columns, rows, slots):
    dock, desktop = set(), set()
    for node in layout:
        screen = int(attr(node, 'screen', 0))
        if attr(node, 'container') == '-101':
            if not 0 <= screen < slots or screen in dock:
                raise ValueError(f'unreachable or duplicate dock rank {screen} for {slots} slots')
            dock.add(screen)
            continue
        x, y = int(attr(node, 'x')), int(attr(node, 'y'))
        if y < 0:
            y += rows
        if x < 0:
            x += columns
        for i in range(x, x + int(attr(node, 'spanX', 1))):
            for j in range(y, y + int(attr(node, 'spanY', 1))):
                key = (screen, i, j)
                if key in desktop or not (0 <= i < columns and 0 <= j < rows):
                    raise ValueError(f'unreachable or duplicate desktop cell {key}')
                desktop.add(key)
    print(f'PASS {columns}x{rows} dock {sorted(dock)}, {len(desktop)} occupied desktop cells')


if __name__ == '__main__':
    checked = 0
    for profile in ET.parse(XML / 'device_profiles.xml').getroot():
        name = attr(profile, 'defaultLayoutId')
        if name and attr(profile, 'numRows'):
            validate(ET.parse(XML / (name.split('/')[-1] + '.xml')).getroot(),
                     *(int(attr(profile, key)) for key in ('numColumns', 'numRows', 'numHotseatIcons')))
            checked += 1
    if checked < 3:
        raise SystemExit('Missing expected profile coverage')
