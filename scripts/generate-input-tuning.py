#!/usr/bin/env python3
"""唯一配置 config/input-tuning.json → 两端编译常量；--check 用于交付校验。"""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CONFIG = ROOT / 'config/input-tuning.json'

def literal(value, kind):
    if isinstance(value, bool):
        return str(value).lower()
    if isinstance(value, list):
        return '[' + ', '.join(str(v) for v in value) + ']'
    suffix = {'Long': 'L', 'Float': 'f'}.get(kind, '')
    return str(value) + suffix

def outputs():
    config = json.loads(CONFIG.read_text())
    mapping_names = {'slowGain', 'fastGain', 'fastSpeed', 'defaultDeadzone', 'maxMotionGap', 'dragSensitivityRatio', 'defaultSensitivity', 'defaultAccelerationEnabled', 'defaultAccelerationStrength', 'defaultDragPrecisionEnabled', 'defaultScrollSpeed', 'sensitivityChoices', 'deadzoneChoices', 'scrollSpeedChoices', 'accelerationStrengthChoices'}
    config['HidTuning'] = config['HidTuning'] + [v for v in config['ReceiverTuning'] if v['name'] in mapping_names]
    notice = '// 自动生成，请只编辑 config/input-tuning.json，再运行 scripts/generate-input-tuning.py。\n'
    kotlin = notice + 'package local.wearshifter.core\n\n'
    for name in ('GestureTuning', 'InputTuning', 'HidTuning'):
        kotlin += f'object {name} {{\n'
        for item in config[name]:
            kind = item['type']
            declaration = 'val' if kind == '[Double]' else 'const val'
            value = 'listOf(' + ', '.join(str(v) for v in item['value']) + ')' if kind == '[Double]' else literal(item['value'], kind)
            kind = {'[Double]': 'List<Double>', 'Bool': 'Boolean'}.get(kind, kind)
            kotlin += f'    /** {item["description"]} */\n    {declaration} {item["name"]}: {kind} = {value}\n'
        if name == 'InputTuning':
            kotlin += '    fun volumeButton(keyCode: Int): PointerButton? = when (keyCode) { 25 -> PointerButton.LEFT; 24 -> PointerButton.RIGHT; else -> null }\n'
        kotlin += '}\n'
    swift = notice + 'public enum ReceiverTuning {\n'
    for item in config['ReceiverTuning']:
        swift += f'    /// {item["description"]}\n    public static let {item["name"]}: {item["type"]} = {literal(item["value"], item["type"])}\n'
    swift += '}\n'
    return {
        ROOT / 'android-mouse/core/src/main/kotlin/local/wearshifter/core/InputTuning.kt': kotlin,
        ROOT / 'watch-mouse/Sources/WatchMouseCore/ReceiverTuning.swift': swift,
    }

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true')
    check = parser.parse_args().check
    stale = []
    for path, content in outputs().items():
        if check:
            if not path.exists() or path.read_text() != content:
                stale.append(str(path.relative_to(ROOT)))
        else:
            path.write_text(content)
    if stale:
        raise SystemExit('常量未同步：' + ', '.join(stale))
    print('常量一致' if check else '已生成两端常量')

if __name__ == '__main__':
    main()
