"""Read the commands in a workflow `run:` block."""

import shlex


def shell_command_lines(block):
    """Yield logical lines, removing continuations and here-document input.

    Keep quoted multiline strings together so their contents cannot masquerade
    as command lines. Compound shell constructs are not execution evidence.
    """
    pending = ""
    quote = None
    heredocs = []
    for line in block.splitlines(keepends=True):
        if heredocs:
            delimiter, strip_tabs = heredocs[0]
            candidate = line.rstrip("\n")
            if (candidate.lstrip("\t") if strip_tabs else candidate) == delimiter:
                heredocs.pop(0)
            continue
        index = 0
        continued = False
        while index < len(line):
            char = line[index]
            if char == "\\" and quote != "'" and index + 1 < len(line):
                following = line[index + 1]
                if following == "\n":
                    continued = True
                else:
                    pending += char + following
                index += 2
                continue
            if char == "#" and quote is None and (index == 0 or line[index - 1].isspace()):
                break
            if char in ("'", '"'):
                if quote is None:
                    quote = char
                elif quote == char:
                    quote = None
            pending += char
            index += 1
        if continued or quote is not None:
            continue
        # Preserve quotes here: echo '<<' EOF does not open a here-document.
        lexer = shlex.shlex(pending, posix=False, punctuation_chars="<>;|&()")
        lexer.whitespace_split = True
        try:
            words = list(lexer)
        except ValueError:
            words = []
        for index, word in enumerate(words[:-1]):
            if word == "<<":
                delimiter = words[index + 1]
                strip_tabs = delimiter.startswith("-")
                if delimiter == "-" and index + 2 < len(words):
                    delimiter = words[index + 2]
                elif strip_tabs:
                    delimiter = delimiter[1:]
                heredocs.append(("".join(shlex.split(delimiter)), strip_tabs))
        yield pending
        pending = ""
