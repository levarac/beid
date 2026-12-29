#!/usr/bin/env python3
"""List which SwiftUI APIs of the join screen a replacement framework declares.

This reads source text. It does not compile anything, so "declared" does not
mean that the call in the app type-checks or that it behaves like SwiftUI. An
API that is not declared, or is marked unavailable, cannot compile.

usage: api_inventory.py NAME=CHECKOUT/Sources [NAME=... ] [--details]
"""

import pathlib
import re
import sys

# What it is called in the app, and a pattern for its declaration. The list
# covers EventCodeEntryView and the design-system code that it draws with.
APIS = [
    ("ScrollView", r"struct ScrollView\b"),
    ("VStack / HStack / ZStack", r"struct ZStack\b"),
    ("Text(LocalizedStringKey)", r"struct LocalizedStringKey\b"),
    ("Text(verbatim:)", r"init\(verbatim\b"),
    ("Text(LocalizedStringResource)", r"init\(_ \w+: LocalizedStringResource\b"),
    ("TextField", r"(struct|class) TextField\b"),
    ("TextField(prompt:)", r"init\(.*text: Binding<String>, prompt: Text\?"),
    ("Button", r"(struct|class) Button\b"),
    ("Button(role:)", r"init\(role: ButtonRole\?"),
    ("Circle / Rectangle / Capsule", r"(struct|class) Capsule\b"),
    ("@State", r"(struct|class) State\b"),
    ("@StateObject", r"(struct|class|typealias) StateObject\b"),
    ("@EnvironmentObject", r"(struct|class) EnvironmentObject\b"),
    ("@Environment(\\.dismiss)", r"var dismiss: DismissAction"),
    ("@Environment(\\.horizontalSizeClass)", r"var horizontalSizeClass\b"),
    ("@FocusState", r"(struct|class) FocusState\b"),
    ("@ScaledMetric", r"(struct|class) ScaledMetric\b"),
    ("ViewModifier", r"protocol ViewModifier\b"),
    ("accessibilityIdentifier", r"func accessibilityIdentifier\("),
    ("accessibilityLabel(Text)", r"func accessibilityLabel\(_ \w+: Text\b"),
    ("accessibilityHidden", r"func accessibilityHidden\("),
    ("onAppear / onDisappear", r"func onDisappear\("),
    ("onChange(of:) with old and new", r"func onChange<.*\((_ \w+: )?V, (_ \w+: )?V\)"),
    ("onSubmit", r"func onSubmit\("),
    ("submitLabel", r"func submitLabel\("),
    ("focused", r"func focused\w*[<(]"),
    ("disabled", r"func disabled\("),
    ("sheet(isPresented:)", r"func sheet\b.*isPresented"),
    ("navigationDestination(isPresented:)", r"func navigationDestination\b.*isPresented"),
    ("scrollDismissesKeyboard", r"func scrollDismissesKeyboard\("),
    ("textInputAutocapitalization", r"func textInputAutocapitalization\("),
    ("autocorrectionDisabled", r"func autocorrectionDisabled\("),
    ("buttonStyle", r"func buttonStyle[<(]"),
    ("buttonBorderShape", r"func buttonBorderShape\("),
    ("contentShape", r"func contentShape[<(]"),
    ("allowsHitTesting", r"func allowsHitTesting\("),
    ("ignoresSafeArea", r"func ignoresSafeArea[<(]"),
    ("fixedSize", r"func fixedSize\("),
    ("foregroundStyle", r"func foregroundStyle[<(]"),
    ("tint", r"func tint[<(]"),
    ("overlay", r"func overlay[<(]"),
    ("Font.custom(relativeTo:)", r"func custom\(.*relativeTo"),
    ("tracking", r"func tracking\("),
    ("lineSpacing", r"func lineSpacing\("),
    ("lineHeight", r"func lineHeight\("),
    ("textCase", r"func textCase\("),
]

DARWIN = re.compile(r"os\((iOS|macOS|visionOS|tvOS|watchOS)\)|canImport\((Darwin|UIKit|AppKit)\)")

# The same name on a scene, a tab, a menu item or a glass effect is another API.
NOT_A_VIEW = re.compile(r"-> (some |any )?(Scene|TabContent|CommandMenuItem|Glass)\b")


def declarations(root):
    """Every public declaration line, with why it might be out of reach."""
    for path in sorted(pathlib.Path(root).rglob("*.swift")):
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
        conditions = []
        public_extension = False
        for index, line in enumerate(lines):
            text = line.strip()
            if text.startswith("#if"):
                conditions.append(text)
            elif text.startswith(("#elseif", "#else")) and conditions:
                conditions[-1] = f"not ({conditions[-1]})" if text == "#else" else text
            elif text.startswith("#endif") and conditions:
                conditions.pop()
            if re.match(r"(public |package |private |fileprivate |internal )?extension\b", line):
                public_extension = line.startswith("public ")
            if text.startswith("//") or not re.search(r"\b(func|init|var|struct|class|protocol|typealias)\b", text):
                continue
            if not (re.search(r"\bpublic\b", text) or public_extension and re.match(r"(static )?(func|init|var)\b", text)):
                continue
            # A signature can continue on the next lines.
            signature = text
            for following in lines[index + 1:index + 12]:
                if "{" in signature or not re.search(r"\b(func|init)\b", text):
                    break
                signature += " " + following.strip()
            if NOT_A_VIEW.search(signature):
                continue
            attributes = []
            above = index - 1
            while above >= 0 and re.match(r"\s*(@|//)", lines[above]):
                attributes.append(lines[above].strip())
                above -= 1
            state = "declared"
            if any("unavailable" in a for a in attributes if a.startswith("@available")):
                state = "unavailable"
            elif any(DARWIN.search(c) and not c.startswith("not (") for c in conditions):
                state = "apple-only"
            yield state, f"{path}:{index + 1}", signature


def best(found):
    order = ["declared", "apple-only", "unavailable"]
    return min(found, key=lambda item: order.index(item[0])) if found else ("absent", "", "")


def main():
    details = "--details" in sys.argv
    sources = [a.split("=", 1) for a in sys.argv[1:] if "=" in a]
    if not sources:
        sys.exit(__doc__)
    table = {}
    for name, root in sources:
        lines = list(declarations(root))
        if not lines:
            sys.exit(f"no Swift declarations under {root}")
        for api, pattern in APIS:
            table[api, name] = best([d for d in lines if re.search(pattern, d[2])])
    print("| API | " + " | ".join(n for n, _ in sources) + " |")
    print("| --- |" + " --- |" * len(sources))
    for api, _ in APIS:
        print(f"| `{api}` | " + " | ".join(table[api, n][0] for n, _ in sources) + " |")
    for name, _ in sources:
        missing = [api for api, _ in APIS if table[api, name][0] != "declared"]
        print(f"\n{name}: {len(APIS) - len(missing)} of {len(APIS)} declared for Linux")
    if details:
        for (api, name), (state, where, text) in table.items():
            print(f"{name}\t{state}\t{api}\t{where}\t{text}")


if __name__ == "__main__":
    main()
