"""Wyciąga literały tekstowe z Kotlina (z szablonami ${...}/$x jako {}) i z Pythona (f-stringi jako {})."""
import re, sys, json, os

def kotlin_strings(src):
    out = []  # (template, has_concat_neighbor)
    i, n = 0, len(src)
    def read_string(i):
        # src[i] == '"' ; returns (template, pieces_of_nested_literals, end)
        triple = src.startswith('"""', i)
        q = '"""' if triple else '"'
        i += len(q)
        buf = []; nested = []
        while i < n:
            if src.startswith(q, i):
                return "".join(buf), nested, i + len(q)
            c = src[i]
            if c == '\\' and not triple:
                nx = src[i+1]
                buf.append({'n': '\n', 't': '\t', '"': '"', '\\': '\\', '$': '$', "'": "'"}.get(nx, nx)); i += 2; continue
            if c == '$' and i + 1 < n and src[i+1] == '{':
                depth = 1; j = i + 2
                while j < n and depth:
                    if src[j] == '"':
                        t, nn, j = read_string(j); nested.append(t); nested.extend(nn); continue
                    if src[j] == '{': depth += 1
                    elif src[j] == '}': depth -= 1
                    j += 1
                buf.append('{}'); i = j; continue
            if c == '$' and i + 1 < n and (src[i+1].isalpha() or src[i+1] == '_'):
                j = i + 1
                while j < n and (src[j].isalnum() or src[j] == '_'): j += 1
                buf.append('{}'); i = j; continue
            buf.append(c); i += 1
        return "".join(buf), nested, i
    while i < n:
        if src.startswith('//', i):
            i = src.find('\n', i); i = n if i < 0 else i; continue
        if src.startswith('/*', i):
            i = src.find('*/', i) + 2; continue
        if src[i] == "'":
            j = src.find("'", i + 1 + (src[i+1] == '\\'))
            i = j + 1; continue
        if src[i] == '"':
            t, nested, j = read_string(i)
            before = src[max(0, i-3):i].strip()
            after = src[j:j+3].strip()
            concat = before.endswith('+') or after.startswith('+')
            out.append((t, concat)); out.extend((x, False) for x in nested)
            i = j; continue
        i += 1
    return out

PY_STR = re.compile(r'''(?P<pre>[rRfFbBuU]{0,2})(?P<q>"""|\'\'\'|"|')''')
def py_strings(src):
    import tokenize, io, ast
    out = []
    docs = set()   # docstringi to dokumentacja kodu, nie teksty dla gracza
    for n in ast.walk(ast.parse(src)):
        if isinstance(n, (ast.Module, ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)) and ast.get_docstring(n, clean=False):
            docs.add(ast.get_docstring(n, clean=False))
    for tok in tokenize.generate_tokens(io.StringIO(src).readline):
        if tok.type == tokenize.STRING:
            s = tok.string
            m = re.match(r'([rRfFbBuU]*)("""|\'\'\'|"|\')', s)
            pre, q = m.group(1), m.group(2)
            body = s[len(pre)+len(q):-len(q)]
            if 'f' in pre.lower():
                body = re.sub(r'\{\{', '\x00', body); body = re.sub(r'\}\}', '\x01', body)
                # zagnieżdżone {} w f-stringu
                res = []; depth = 0
                for ch in body:
                    if ch == '{':
                        if depth == 0: res.append('{}')
                        depth += 1
                    elif ch == '}': depth -= 1
                    elif depth == 0: res.append(ch)
                body = ''.join(res).replace('\x00', '{').replace('\x01', '}')
            try:
                if 'r' not in pre.lower(): body = body.encode('utf-8').decode('unicode_escape').encode('latin-1').decode('utf-8')
            except Exception: pass
            if body not in docs:
                out.append((body, False))
        elif tok.type == getattr(tokenize, 'FSTRING_START', -1):
            pass
    return out

POLISH = re.compile(r'[ąćęłńóśźżĄĆĘŁŃÓŚŹŻ]')
WORDS = re.compile(r'[A-Za-zĄĆĘŁŃÓŚŹŻąćęłńóśźż]{2,}')
def displayable(t):
    s = t.strip()
    if not s or not WORDS.search(s): return False
    if re.fullmatch(r'[a-z0-9_./:\-]+', s): return False            # klucze JSON, ścieżki
    if re.fullmatch(r'[A-Z0-9_\-]+', s) and len(s) <= 12: return False  # tickery, stałe
    if s.startswith(('http', 'select', 'SELECT', 'UPDATE', 'INSERT', 'DELETE', 'CREATE')): return False
    if re.fullmatch(r'%[\d.,]*[a-z]', s): return False
    return True

if __name__ == "__main__":
    res = {}
    for root in sys.argv[1:]:
        for dp, _, fs in os.walk(root):
            for f in fs:
                p = os.path.join(dp, f)
                if f.endswith('.kt'): items = kotlin_strings(open(p).read())
                elif f.endswith('.py') and '/tests/' not in p: items = py_strings(open(p).read())
                else: continue
                for t, concat in items:
                    if displayable(t):
                        e = res.setdefault(t, {"files": set(), "concat": False})
                        e["files"].add(os.path.relpath(p)); e["concat"] |= concat
    json.dump({k: {"files": sorted(v["files"]), "concat": v["concat"]} for k, v in res.items()},
              open(os.environ.get("I18N_OUT", "strings.json"), "w"), ensure_ascii=False, indent=0)
    print(len(res))
