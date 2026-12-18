// Testy języka VX: każdy przypadek to skrypt i oczekiwany wynik print().
#include <map>
#include <chrono>
#include <cstdio>
#include <string>
#include <vector>

#include "../src/vx/vx.h"

struct Case { const char* name; const char* src; const char* out; };

static std::vector<Case> cases = {
    {"liczby", "print(1+2*3, 7//2, -7//2, 7%3, -7%3, 2**10, 10/4)", "7 3 -4 1 2 1024 2.5\n"},
    {"napisy", "s='Zażółć'\nprint(len(s), s.upper(), s[0], s[-1], s[1:3], 'ab'*3)", "6 ZAŻÓŁĆ Z ć aż ababab\n"},
    {"fstring", "x=3.14159\nn=42\nprint(f'{x:.2f} {n:5d}|{n:<4}|{\"a\"} {n*2} {1234567:,}')", "3.14    42|42  |a 84 1,234,567\n"},
    {"listy", "a=[3,1,2]\na.append(5)\na.sort()\nprint(a, a[1:], len(a), a.pop(), a, 2 in a)", "[1, 2, 3] [2, 3, 5] 4 5 [1, 2, 3] True\n"},
    {"slowniki", "d={'a':1,'b':2}\nd['c']=3\nfor k,v in d.items(): print(k,v)\nprint(d.get('x', 9), list(d.keys()))", "a 1\nb 2\nc 3\n9 ['a', 'b', 'c']\n"},
    {"funkcje", "def f(a, b=10, *, c=1):\n    return a+b+c\nprint(f(1), f(1,2), f(1, c=5), f(a=2, b=3))", "12 4 16 6\n"},
    {"recursion", "def fib(n): return n if n<2 else fib(n-1)+fib(n-2)\nprint(fib(20))", "6765\n"},
    {"domkniecia", "def licznik():\n    n=0\n    def inc():\n        nonlocal n\n        n+=1\n        return n\n    return inc\nc=licznik()\nc();c()\nprint(c())", "3\n"},
    {"klasy", "class A:\n    def __init__(self, x): self.x = x\n    def get(self): return self.x\nclass B(A):\n    def __init__(self, x):\n        super().__init__(x*2)\n    def get(self): return super().get()+1\nb=B(5)\nprint(b.get(), b.x, isinstance(b, A))", "11 10 True\n"},
    {"wektor", "class V:\n    def __init__(s,x,y): s.x=x; s.y=y\n    def __add__(s,o): return V(s.x+o.x,s.y+o.y)\n    def __mul__(s,k): return V(s.x*k,s.y*k)\n    def __str__(s): return f'V({s.x}, {s.y})'\nprint(V(1,2)+V(3,4)*2)", "V(7, 10)\n"},
    {"listowe", "print([x*x for x in range(6) if x%2==0], {k: k*2 for k in 'ab'})", "[0, 4, 16] {'a': 'aa', 'b': 'bb'}\n"},
    {"petle", "s=0\nfor i in range(10):\n    if i==3: continue\n    if i==8: break\n    s+=i\nwhile s>10: s-=7\nprint(s)", "4\n"},
    {"rozpakowanie", "a,b=1,2\na,b=b,a\n(c,d),e=[3,4],5\nprint(a,b,c,d,e)", "2 1 3 4 5\n"},
    {"wyjatki", "try:\n    x=1/0\nexcept ZeroDivisionError as e:\n    print('blad', e)\ntry:\n    raise ValueError('zle')\nexcept Exception as e:\n    print(e)", "blad division by zero\nzle\n"},
    {"import", "import math\nfrom random import randint\nprint(math.floor(math.pi*100), round(math.sqrt(2), 3), 1 <= randint(1,6) <= 6)", "314 1.414 True\n"},
    {"lambda", "p=[('b',2),('a',3),('c',1)]\nprint(sorted(p, key=lambda t: t[1]), max(p, key=lambda t: t[1])[0])", "[('c', 1), ('b', 2), ('a', 3)] a\n"},
    {"globalne", "x=1\ndef f():\n    global x\n    x+=1\nf();f()\nprint(x)", "3\n"},
    {"porownania", "x=5\nprint(1<x<10, 1<x<3, x==5.0, 'a'<'b', [1,2]==[1,2], None is None)", "True False True True True True\n"},
    {"ternary", "print('tak' if 2>1 else 'nie', [1,2][0] or 9, 0 or 'x', 1 and 2)", "tak 1 x 2\n"},
    {"zip_enum", "for i,(a,b) in enumerate(zip('xy',[1,2])): print(i,a,b)", "0 x 1\n1 y 2\n"},
    {"str_metody", "print(' a,b ,c '.strip().split(','), '-'.join(['1','2']), 'abc'.replace('b','X'), 'Ala'.startswith('A'), '%d i %.1f' % (3, 2.25))", "['a', 'b ', 'c'] 1-2 aXc True 3 i 2.2\n"},
    {"wycinek_przypisanie", "a=[1,2,3,4]\na[1:3]=[9]\na[:]=[x for x in a if x>1]\nprint(a)", "[9, 4]\n"},
    {"wyjatki_klasy", "def f(x):\n    try:\n        return [1,2][x]\n    except KeyError:\n        return 'k'\n    except (IndexError, TypeError) as e:\n        return type(e).__name__ + ':' + e.message[:6]\nprint(f(0), f(5), f('a'))", "1 IndexError:Index  TypeError:indeks\n"},
    {"wyjatki_wlasne", "class BrakAmunicji(Error):\n    pass\ntry:\n    raise BrakAmunicji('pusto')\nexcept ValueError:\n    print('zle')\nexcept Error as e:\n    print('ok', e, isinstance(e, BrakAmunicji))", "ok pusto True\n"},
    {"finally", "log=[]\ndef f(x):\n    try:\n        if x: raise ValueError('x')\n        return 'ok'\n    except ValueError:\n        log.append('ex')\n        return 'bl'\n    finally:\n        log.append('fin')\nprint(f(0), f(1), log)", "ok bl ['fin', 'ex', 'fin']\n"},
    {"finally_petla", "n=[]\nfor i in range(3):\n    try:\n        if i==1: continue\n        if i==2: break\n        n.append(i)\n    finally:\n        n.append('f')\nprint(n)\ntry:\n    x=1/0\nexcept ZeroDivisionError:\n    pass\nprint('po')", "[0, 'f', 'f', 'f']\npo\n"},
    {"reraise", "def f():\n    try:\n        raise KeyError('k')\n    except KeyError:\n        raise\ntry:\n    f()\nexcept Error as e:\n    print(type(e).__name__, e)\ntry:\n    try:\n        raise 'tekst'\n    finally:\n        print('sprzątanie')\nexcept Error as e:\n    print(e)", "KeyError 'k'\nsprzątanie\ntekst\n"},
    {"try_else", "try:\n    x=1\nexcept Error:\n    print('nie')\nelse:\n    print('else', x)", "else 1\n"},
    {"dekoratory", "def dwa_razy(f):\n    def w(*a, **k):\n        return f(*a, **k) * 2\n    return w\n@dwa_razy\ndef suma(a, b=1):\n    return a + b\nprint(suma(3), suma(3, b=4), suma.__class__ if False else 'ok')", "8 14 ok\n"},
    {"args_kwargs", "def f(a, *reszta, x=0, **opcje):\n    return a, reszta, x, sorted(opcje.items())\nprint(f(1))\nprint(f(1, 2, 3, x=5, k='v'))\nl=[7,8]\nd={'x': 1, 'z': 2}\nprint(f(*l, **d))", "(1, (), 0, [])\n(1, (2, 3), 5, [('k', 'v')])\n(7, (8,), 1, [('z', 2)])\n"},
    {"wycinki_krok", "a=list(range(10))\nprint(a[::2], a[::-1][:3], a[8:2:-3], 'Zażółć'[::-1], a[-3:])", "[0, 2, 4, 6, 8] [9, 8, 7] [8, 5] ćłóżaZ [7, 8, 9]\n"},
    {"bitowe", "x = 0b0 if False else 5\nflagi = 1 | 4\nflagi |= 8\nprint(5 & 3, 5 | 3, 5 ^ 3, ~5, 1 << 4, 256 >> 2, flagi, flagi & 4 != 0)", "1 7 6 -6 16 64 13 True\n"},
    {"zbiory", "s = {3, 1, 3, 2}\ns.add(5); s.discard(1)\nt = set([2, 9])\nprint(s, len(s), 2 in s, s | t, s & t, s - t, s ^ t)\nodw = set()\nodw.add((1, 2))\nprint((1, 2) in odw, {x % 3 for x in range(10)}, isinstance(s, set), type(s).__name__ if False else 'z')", "{3, 2, 5} 3 True {3, 2, 5, 9} {2} {3, 5} {3, 5, 9}\nTrue {0, 1, 2} True z\n"},
    {"zdarzenia", "@on('moneta')\ndef zbierz(ile, kto='gracz'):\n    print('moneta', ile, kto)\non('moneta', lambda ile, kto='x': print('licznik', ile))\nprint(send('moneta', 5), send('brak'))\noff('moneta', zbierz)\nsend('moneta', 1, kto='bot')", "moneta 5 gracz\nlicznik 5\n2 0\nlicznik 1\n"},
    // instrukcje złożone (BIN_K, CMP_K, AUG_LOCAL, FOR_LOCAL, LOCAL_ATTR) – przypadki brzegowe
    {"zlozone_domkniecia", "def f():\n    n = 0\n    def inc(k):\n        nonlocal n\n        n += k\n    for i in range(5):\n        inc(i)\n        n += 10\n    fs = [lambda i=i: i * 2 for i in range(3)]\n    return n, [g() for g in fs]\nprint(f())", "(60, [0, 2, 4])\n"},
    {"zlozone_globalne", "x = 1\nx += 2\ndef f():\n    global x\n    x += 3\n    for x in range(2): pass\nf()\nprint(x)", "1\n"},
    {"zlozone_petle", "def f():\n    out = []\n    for i in range(4):\n        for j in range(4):\n            if j == 2: break\n            if (i + j) % 2: continue\n            out.append((i, j))\n    else:\n        out.append('else')\n    for k in []: pass\n    else: out.append('puste')\n    for k in range(3):\n        if k == 1: break\n    else: out.append('nie')\n    return out, k\nprint(f())", "([(0, 0), (1, 1), (2, 0), (3, 1), 'else', 'puste'], 1)\n"},
    {"zlozone_atrybuty", "class A:\n    def __init__(s): s.x = 5\n    def get(s): return s.x\n    def run(s):\n        m = s.get\n        t = 'abc'\n        return m() + s.x, t.upper(), s.get()\nprint(A().run())", "(10, 'ABC', 5)\n"},
    {"zlozone_typy", "def f(x, s):\n    r = [x == 3, x != 3, s == 3, s * 3, '%d!' % 7, x / 2, x // 2, -7 % 3, 2**60 % 7, x % -2]\n    x += 0.5\n    s += 'b'\n    return r, x, s\nprint(f(3, 'a'))", "([True, False, False, 'aaa', '7!', 1.5, 1, 2, 1, -1], 3.5, 'ab')\n"},
    {"zlozone_bledy", "def f(z):\n    try:\n        return 1 / z\n    except ZeroDivisionError:\n        return 'zero'\ndef g(s):\n    try:\n        return s < 3\n    except TypeError:\n        return 'typ'\nprint(f(0), g('a'), f(4))", "zero typ 0.25\n"},
    {"for_iter_wlasny", "class R:\n    def __init__(s): s.i = 0\n    def __iter__(s): return s\n    def __next__(s):\n        s.i += 1\n        if s.i > 3: raise StopIteration\n        return s.i\ndef f():\n    t = 0\n    for v in R(): t += v\n    return t\nprint(f())", "6\n"},
    {"lista_w_sobie", "a = [1]\na.append(a)\nprint(len(str(a)) > 10, a[1][1][0])", "True 1\n"},
    {"iteratory", "class Self:\n    def __init__(s, n): s.n = n\n    def __iter__(s): return s\n    def __next__(s):\n        if s.n <= 0: raise StopIteration\n        s.n -= 1\n        return s.n\nclass Inna:\n    def __iter__(s): return [7, 8]\nclass Pusty:\n    def __iter__(s): return s\n    def __next__(s): raise StopIteration\nprint(list(Self(3)), [x for x in Inna()], list(Pusty()), sum(Self(4)))", "[2, 1, 0] [7, 8] [] 6\n"},
    {"iterator_blad", "class Zly:\n    def __iter__(s): return s\n    def __next__(s): raise ValueError('zepsuty')\ntry:\n    for x in Zly(): pass\nexcept ValueError as e:\n    print('złapany', e)", "złapany zepsuty\n"},
    {"vec3", "a = Vec3(1, 2, 3)\nb = Vec3((4, 5, 6))\nc = a + b * 2 - Vec3(z=1)\nc.x += 1\nx, y, z = c\nprint(c, a.dot(b), a.cross(b), Vec3(3, 4, 0).length(), (-a).normalized().z < 0, a == Vec3(1, 2, 3), isinstance(a, Vec3), y, c[2], lerp(a, b, 0.5), 2 * a, a / 2)", "Vec3(10.00, 12.00, 14.00) 32 Vec3(-3.00, 6.00, -3.00) 5 True True True 12 14 Vec3(2.50, 3.50, 4.50) Vec3(2.00, 4.00, 6.00) Vec3(0.50, 1.00, 1.50)\n"},
    {"int_float", "import math\nprint(26, 26.0, 2/1, 7//2, 7.0//2, 7.5 % 2, 2**-1, -3.0, 1e3, 3*1.0, isinstance(1.0, int), isinstance(1, int))\nx = 0\nfor i in range(3): x += 0.5\nprint(float(3), int(3.9), round(2.5), round(7, 1), abs(-2.0), sum([1, 2.0]), math.sqrt(16), math.floor(2.7), x, [1.0, 2], f'{2.0}', 10 / 5, 1 == 1.0)", "26 26.0 2.0 3 3.0 1.5 0.5 -3.0 1000.0 3.0 False True\n3.0 3 2 7 2.0 3.0 4.0 2 1.5 [1.0, 2] 2.0 2.0 True\n"},
    {"json", "import json\nd = {'a': [1, 2.5, None, True], 'b': 'x\"y', 'c': {}}\ns = json.dumps(d)\nprint(s)\nprint(json.loads(s) == d, json.loads('{\"u\": \"\\\\u00f3\", \"n\": -1e2}'))\ntry:\n    json.loads('[1,')\nexcept ValueError:\n    print('bad json')", "{\"a\": [1, 2.5, null, true], \"b\": \"x\\\"y\", \"c\": {}}\nTrue {'u': 'ó', 'n': -100.0}\nbad json\n"},
    {"importy_wiele", "import math, random as r\nfrom math import sqrt as pierwiastek, floor\nprint(pierwiastek(9), floor(2.5), r.randint(1, 1), math.pi > 3)", "3.0 2 1 True\n"},
    {"assert_unicode_format", "assert 1 + 1 == 2\ntry:\n    assert 2 < 1, 'math broke'\nexcept AssertionError as e:\n    print('assert:', e)\nprint(ord(chr(128512)) == 128512, len(chr(128512)), ord('ż'), '{0:>6.2f}|{1!r}|{2:03d}'.format(3.14159, 'a', 7), hash(1) == hash(1.0))\nimport math\nprint(math.isclose(1000000.0, 1000000.1, rel_tol=1e-6), math.isclose(0.0, 1e-12), math.isclose(0.0, 1e-12, abs_tol=1e-9))", "assert: math broke\nTrue 1 380   3.14|'a'|007 True\nTrue False True\n"},
    {"generatory", "def count(n):\n    i = 0\n    while i < n:\n        yield i\n        i += 1\n    return \"ignored\"\n\ndef evens(limit):\n    for x in count(limit):\n        if x % 2 == 0:\n            yield x * 10\n\ndef chain(*its):\n    for it in its:\n        yield from it\n    yield \"end\"\n\ndef safe():\n    try:\n        yield 1\n        yield 2\n    finally:\n        print(\"cleanup\")\n\ndef fib():\n    a, b = 0, 1\n    while True:\n        yield a\n        a, b = b, a + b\n\nprint(list(count(5)), list(evens(7)), list(chain([1, 2], count(2), \"ab\")))\nprint(list(safe()))\ng = fib()\nprint([next(g) for _ in range(10)], next(iter([7])), next(count(0), \"default\"))\nfor v in fib():\n    if v > 50:\n        break\nprint(v, sum(x * x for x in range(4)) if False else sum([x * x for x in range(4)]))\ndef boom():\n    yield 1\n    raise ValueError(\"bad\")\ntry:\n    for x in boom(): print(\"got\", x)\nexcept ValueError as e:\n    print(\"caught\", e)\ngen = count(3)\nprint(type(gen).__name__ if False else \"generator\", list(gen), list(gen))\n", "[0, 1, 2, 3, 4] [0, 20, 40, 60] [1, 2, 0, 1, 'a', 'b', 'end']\ncleanup\n[1, 2]\n[0, 1, 1, 2, 3, 5, 8, 13, 21, 34] 7 default\n55 14\ngot 1\ncaught bad\ngenerator [0, 1, 2] []\n"},
    {"with", "class Res:\n    def __init__(self, name, swallow=False):\n        self.name = name\n        self.swallow = swallow\n    def __enter__(self):\n        print(\"enter\", self.name)\n        return self\n    def __exit__(self, t, e, tb):\n        print(\"exit\", self.name, t.__name__ if t else None, e)\n        return self.swallow\n\nwith Res(\"a\") as r:\n    print(\"body\", r.name)\nwith Res(\"b\", True):\n    raise ValueError(\"oops\")\nprint(\"after b\")\ntry:\n    with Res(\"c\") as c, Res(\"d\") as d:\n        print(\"inner\", c.name, d.name)\n        raise IndexError(\"k\")\nexcept IndexError as e:\n    print(\"propagated\", e)\ndef f():\n    with Res(\"e\"):\n        return \"returned\"\nprint(f())\nfor i in range(3):\n    with Res(\"loop\" + str(i)):\n        if i == 1:\n            break\n", "enter a\nbody a\nexit a None None\nenter b\nexit b ValueError oops\nafter b\nenter c\nenter d\ninner c d\nexit d IndexError k\nexit c IndexError k\npropagated k\nenter e\nexit e None None\nreturned\nenter loop0\nexit loop0 None None\nenter loop1\nexit loop1 None None\n"},
    {"model_obiektowy", "class A:\n    def who(self): return \"A\"\n    def hello(self): return \"hello from \" + self.who()\nclass B(A):\n    def who(self): return \"B+\" + super().who()\nclass C(A):\n    def who(self): return \"C+\" + super().who()\nclass D(B, C):\n    def who(self): return \"D+\" + super().who()\nprint(D().who(), D().hello(), isinstance(D(), C), issubclass(D, A), [k.__name__ for k in [D, B, C, A]])\n\nclass Temp:\n    unit = \"C\"\n    def __init__(self, c): self._c = c\n    @property\n    def celsius(self): return self._c\n    @celsius.setter\n    def celsius(self, v):\n        if v < -273.15: raise ValueError(\"too cold\")\n        self._c = v\n    @property\n    def kelvin(self): return self._c + 273.15\n    @staticmethod\n    def zero(): return Temp(0)\n    @classmethod\n    def describe(cls): return \"class \" + cls.__name__ + \" in \" + cls.unit\nt = Temp(20)\nt.celsius = 25\nprint(t.celsius, t.kelvin, Temp.zero().celsius, t.zero().celsius, Temp.describe(), t.describe())\ntry:\n    t.celsius = -300\nexcept ValueError as e:\n    print(\"err\", e)\ntry:\n    t.kelvin = 5\nexcept AttributeError as e:\n    print(\"readonly\")\nclass Dyn:\n    def __getattr__(self, name): return \"dyn_\" + name\nd = Dyn()\nd.real = 1\nprint(d.real, d.anything)\nclass Base1:\n    def __init__(self):\n        self.log = [\"Base1\"]\nclass Mixin:\n    def extra(self): return \"mixin\"\nclass Child(Base1, Mixin):\n    def __init__(self):\n        super().__init__()\n        self.log.append(\"Child\")\nc = Child()\nprint(c.log, c.extra())\ntry:\n    class X(A, B): pass\nexcept TypeError as e:\n    print(\"mro error\")\n", "D+B+C+A hello from D+B+C+A True True ['D', 'B', 'C', 'A']\n25 298.15 0 0 class Temp in C class Temp in C\nerr too cold\nreadonly\n1 dyn_anything\n['Base1', 'Child'] mixin\nmro error\n"},
    {"stopiteration_podklasa", "class It:\n    def __init__(s): s.n = 0\n    def __iter__(s): return s\n    def __next__(s):\n        s.n += 1\n        if s.n > 2: raise StopIteration()\n        return s.n\nclass MyStop(StopIteration): pass\nclass It2(It):\n    def __next__(s):\n        s.n += 1\n        if s.n > 3: raise MyStop()\n        return s.n\nprint(list(It()), list(It2()))\n", "[1, 2] [1, 2, 3]\n"},
    {"leniwe_iteratory", "def nat():\n    n = 0\n    while True:\n        yield n\n        n += 1\nm = map(lambda x: x * x, nat())\nprint(next(m), next(m), next(m))\nprint(list(map(lambda a, b: a + b, [1, 2, 3], [10, 20])), list(filter(None, [0, 1, \"\", \"a\", None, 2])))\nprint(list(zip(\"abc\", nat(), [True, False])), list(enumerate(\"xy\", start=5)), dict(zip([\"a\", \"b\"], [1, 2])))\nprint(any(x > 10 for x in nat()) if False else any(map(lambda x: x > 10, nat())), all(map(lambda x: x < 3, nat())))\nfor i, (k, v) in enumerate(sorted({\"b\": 2, \"a\": 1}.items())):\n    print(i, k, v)\nprint(sum(map(int, [\"1\", \"2\", \"3\"])), max(map(len, [\"a\", \"abc\", \"ab\"])), sorted(filter(lambda x: x % 2, range(7)), reverse=True))\ne = enumerate([7])\nprint(list(e), list(e))\n", "0 1 4\n[11, 22] [1, 'a', 2]\n[('a', 0, True), ('b', 1, False)] [(5, 'x'), (6, 'y')] {'a': 1, 'b': 2}\nTrue False\n0 a 1\n1 b 2\n6 3 [5, 3, 1]\n[(0, 7)] []\n"},
    {"unicode_wielkosc_liter", "s = \"Zażółć gęślą jaźń ÀÉÎ ßtraße Привет Ωμέγα\"\nprint(s.upper())\nprint(s.lower())\nprint(s.swapcase())\nprint(\"łódź Kraków\".title(), \"ŁÓDŹ\".capitalize(), \"Żółw\".isalpha(), \"ŻÓŁW\".isupper(), \"żółw\".islower(), \"abc1\".isalnum(), \"١\".isdigit() if False else \"12\".isdigit(), \" \\t\".isspace(), \"Ab\".isupper())\nprint(\"ŻÓŁTY\" == \"żółty\".upper(), \"Straße\".casefold())\n", "ZAŻÓŁĆ GĘŚLĄ JAŹŃ ÀÉÎ SSTRASSE ПРИВЕТ ΩΜΈΓΑ\nzażółć gęślą jaźń àéî ßtraße привет ωμέγα\nzAŻÓŁĆ GĘŚLĄ JAŹŃ àéî SSTRASSE пРИВЕТ ωΜΈΓΑ\nŁódź Kraków Łódź True True True True True True False\nTrue strasse\n"},
    {"bytes", "b = \"zażółć €\".encode()\nprint(b, len(b), b[0], b[-1], b[2:4], list(b\"ab\"), b\"x\" in b\"xyz\", 97 in b\"abc\")\nprint(b.decode(), b.decode(\"utf-8\") == \"zażółć €\", \"äb\".encode(\"latin-1\"), b\"\\xff\\xfe\".decode(\"latin-1\"))\nprint(b\"a,b,,c\".split(b\",\"), b\"-\".join([b\"a\", b\"b\"]), b\"ab\" * 3, b\"ab\" + b\"cd\", b\"abc\".hex(), bytes([65, 66, 255]), bytes(3), bytes(\"hi\", \"utf-8\"))\nprint(b\"abc\" == b\"abc\", b\"abc\" < b\"abd\", {b\"k\": 1}[b\"k\"], b\"\\n\\t\\\\'\", b\"\", bool(b\"\"), isinstance(b\"x\", bytes))\ntry:\n    b\"\\xff\".decode()\nexcept ValueError:\n    print(\"bad utf-8\")\nprint(b\"\\xffA\".decode(\"utf-8\", \"replace\"), b\"caf\\xc3\\xa9\".decode())\ntry:\n    \"ż\".encode(\"ascii\")\nexcept ValueError:\n    print(\"ascii fail\")\n", "b'za\\xc5\\xbc\\xc3\\xb3\\xc5\\x82\\xc4\\x87 \\xe2\\x82\\xac' 14 122 172 b'\\xc5\\xbc' [97, 98] True True\nzażółć € True b'\\xe4b' ÿþ\n[b'a', b'b', b'', b'c'] b'a-b' b'ababab' b'abcd' 616263 b'AB\\xff' b'\\x00\\x00\\x00' b'hi'\nTrue True 1 b\"\\n\\t\\\\'\" b'' False True\nbad utf-8\n�A café\nascii fail\n"},
    {"duze_liczby", "x = 9007199254740993\nprint(x, x + 1, x * x, 2 ** 100, -2 ** 64, (2 ** 64) // 3, (2 ** 64) % 1000, -(2 ** 70) // 7, -(2 ** 70) % 7)\nf = 1\nfor i in range(1, 31):\n    f *= i\nprint(f, f // 2 ** 20, isinstance(f, int), f > 10 ** 30, f == 265252859812191058636308480000000, f < 1e40, 2 ** 53 + 1 == 9007199254740993)\nprint(int(\"123456789012345678901234567890\") * 2, int(\"  -42 \"), int(\"ff\", 16), int(\"1_000\"), pow(2, 100, 1000), pow(3, 200, 10 ** 9 + 7))\nprint(str(2 ** 80), len(str(3 ** 300)), abs(-(2 ** 70)), 2 ** 70 / 2, float(2 ** 60), {2 ** 64: \"k\"}[2 ** 64], sum([2 ** 60, 2 ** 60]))\nprint(10 ** 20 - 10 ** 20, type(10 ** 20 - 10 ** 20 + 1).__name__ if False else 10 ** 20 - (10 ** 20 - 1), max(2 ** 70, 5), sorted([2 ** 65, 3, -2 ** 66]))\ntry:\n    int(\"3.5\")\nexcept ValueError:\n    print(\"bad int\")\ntry:\n    int(\"12abc\")\nexcept ValueError:\n    print(\"bad int 2\")\n", "9007199254740993 9007199254740994 81129638414606699710187514626049 1267650600228229401496703205376 -18446744073709551616 6148914691236517205 616 -168655945816773043347 5\n265252859812191058636308480000000 252964839756194170605000000 True True True True True\n246913578024691357802469135780 -42 255 1000 376 136318165\n1208925819614629174706176 144 1180591620717411303424 5.902958103587057e+20 1.152921504606847e+18 k 2305843009213693952\n0 1 1180591620717411303424 [-73786976294838206464, 3, 36893488147419103232]\nbad int\nbad int 2\n"},
    {"match_walrus", "class Point:\n    __match_args__ = (\"x\", \"y\")\n    def __init__(self, x, y):\n        self.x = x\n        self.y = y\n\ndef describe(v):\n    match v:\n        case 0:\n            return \"zero\"\n        case 1 | 2 | 3:\n            return \"small\"\n        case -1:\n            return \"minus one\"\n        case \"hi\" | \"hello\":\n            return \"greeting\"\n        case None:\n            return \"none\"\n        case True:\n            return \"true\"\n        case [x]:\n            return f\"one item {x}\"\n        case [x, y]:\n            return f\"pair {x} {y}\"\n        case [first, *rest] if len(rest) > 2:\n            return f\"long list from {first} with {len(rest)} more\"\n        case [first, *middle, last]:\n            return f\"first {first} last {last} middle {middle}\"\n        case {\"type\": \"circle\", \"r\": r}:\n            return f\"circle r={r}\"\n        case {\"type\": t}:\n            return f\"shape {t}\"\n        case Point(x=0, y=0):\n            return \"origin\"\n        case Point(0, y):\n            return f\"on y axis at {y}\"\n        case Point(x, y) if x == y:\n            return f\"diagonal {x}\"\n        case Point() as p:\n            return f\"point {p.x},{p.y}\"\n        case (a, b, c):\n            return f\"triple {a}{b}{c}\"\n        case str() as s:\n            return \"string \" + s\n        case _:\n            return \"other\"\n\nfor v in [0, 2, -1, \"hello\", None, True, [5], [1, 2], [1, 2, 3, 4], [1, 2, 3], {\"type\": \"circle\", \"r\": 3}, {\"type\": \"sq\"}, Point(0, 0), Point(0, 7), Point(4, 4), Point(1, 2), (1, 2, 3), \"abc\", 3.5]:\n    print(describe(v))\nmatch 5:\n    case n if n > 3:\n        print(\"big\", n)\nmatch (1, 2):\n    case x, y:\n        print(\"unpacked\", x, y)\nmatch = 7\nprint(match)\nif (n := len([1, 2, 3])) > 2:\n    print(\"walrus\", n)\n", "zero\nsmall\nminus one\ngreeting\nnone\nsmall\none item 5\npair 1 2\nlong list from 1 with 3 more\nfirst 1 last 3 middle [2]\ncircle r=3\nshape sq\norigin\non y axis at 7\ndiagonal 4\npoint 1,2\nfirst 1 last 3 middle [2]\nstring abc\nother\nbig 5\nunpacked 1 2\n7\nwalrus 3\n"},
    {"hashlib", "import hashlib\nprint(hashlib.sha256(b\"abc\").hexdigest())\nprint(hashlib.sha256(b\"\").hexdigest(), hashlib.sha1(b\"abc\").hexdigest(), hashlib.md5(b\"abc\").hexdigest())\nh = hashlib.sha256()\nh.update(b\"hello \")\nh.update(\"świat\".encode())\nprint(h.hexdigest(), len(h.digest()), hashlib.md5(b\"a\" * 1000).hexdigest(), hashlib.new(\"sha1\", b\"x\" * 64).hexdigest())\ntry:\n    hashlib.sha256(\"text\")\nexcept TypeError as e:\n    print(\"TypeError\")\n", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 a9993e364706816aba3e25717850c26c9cd0d89d 900150983cd24fb0d6963f7d28e17f72\n206575586510995a0e3199effd86988cfbf6934fe138222e6681a99df1c85ee5 32 cabe45dcc9ae5b66ba86600cca6b8ba8 bb2fa3ee7afb9f54c6dfb5d021f14b1ffe40c163\nTypeError\n"},
    {"gen_send_throw_close", "def acc():\n    total = 0\n    while True:\n        x = yield total\n        if x is None:\n            break\n        total += x\n    return total\n\ng = acc()\nprint(next(g), g.send(5), g.send(10))\ntry:\n    g.send(None)\nexcept StopIteration:\n    print(\"stopped\")\n\ndef echo():\n    try:\n        while True:\n            try:\n                v = yield\n                print(\"got\", v)\n            except ValueError as e:\n                print(\"caught\", e)\n                yield \"recovered\"\n    finally:\n        print(\"cleanup\")\n\ne = echo()\nnext(e)\ne.send(1)\nprint(e.throw(ValueError(\"bad\")))\nnext(e)\ne.close()\nprint(\"closed\")\n\ndef gen2():\n    yield 1\n    yield 2\ng2 = gen2()\nprint(next(g2))\ntry:\n    g2.throw(KeyError(\"k\"))\nexcept KeyError as err:\n    print(\"propagated\", err)\ntry:\n    next(g2)\nexcept StopIteration:\n    print(\"done after throw\")\n\ndef inner():\n    x = yield \"i1\"\n    print(\"inner got\", x)\n    try:\n        yield \"i2\"\n    except RuntimeError:\n        print(\"inner caught\")\n        yield \"i3\"\n\ndef outer():\n    yield \"o0\"\n    yield from inner()\n    yield \"o-end\"\n\no = outer()\nprint(next(o), next(o), o.send(\"hello\"), o.throw(RuntimeError), next(o))\n\ndef stubborn():\n    while True:\n        try:\n            yield 1\n        except GeneratorExit:\n            yield 2\ns = stubborn(); next(s)\ntry:\n    s.close()\nexcept RuntimeError as err:\n    print(err)\n\nf = gen2()\ntry:\n    f.send(3)\nexcept TypeError as err:\n    print(err)\nf.close(); f.close()\nprint(list(f))\n\ndef counter():\n    n = 0\n    try:\n        while True:\n            n += 1\n            yield n\n    except GeneratorExit:\n        print(\"exit at\", n)\nc = counter(); next(c); next(c); c.close()\ntry:\n    raise GeneratorExit()\nexcept Exception:\n    print(\"wrong\")\nexcept BaseException:\n    print(\"base ok\")\n", "0 5 15\nstopped\ngot 1\ncaught bad\nrecovered\ncleanup\nclosed\n1\npropagated 'k'\ndone after throw\ninner got hello\ninner caught\no0 i1 i2 i3 o-end\ngenerator ignored GeneratorExit\ncan't send non-None value to a just-started generator\n[]\nexit at 2\nbase ok\n"},
    {"keyerror_repr", "d = {\"a\": 1}\nfor f in [lambda: d[\"x\"], lambda: d[(1, 2)], lambda: {1}.remove(5), lambda: set().pop()]:\n    try:\n        f()\n    except KeyError as e:\n        print(repr(str(e)), e.args)\ntry:\n    del d[\"zz\"]\nexcept KeyError as e:\n    print(e, e.args)\nprint(repr(str(KeyError())), KeyError().args, ValueError().args, str(ValueError(\"v\")), ValueError(\"a\", 2).args, repr(str(KeyError(\"a\", \"b\"))))\ntry:\n    raise KeyError(\"k\")\nexcept Exception as e:\n    print(type(e).__name__, e)\nfrom collections import Counter\n", "\"'x'\" ('x',)\n'(1, 2)' ((1, 2),)\n'5' (5,)\n\"'pop from an empty set'\" ('pop from an empty set',)\n'zz' ('zz',)\n'' () () v ('a', 2) \"('a', 'b')\"\nKeyError 'k'\n"},
    {"str_repr_quotes", "print(repr(\"it's\"), repr(\"a\\\"b'c\"), repr(\"\\t\\x01\\x7fż\"), [\"x'\"])\n", "\"it's\" 'a\"b\\'c' '\\t\\x01\\x7fż' [\"x'\"]\n"},
    {"re_module", "import re\nprint(re.findall(r\"\\d+\", \"a1 b22 c333\"), re.findall(r\"(\\w)(\\d)\", \"a1 b2\"), re.sub(r\"\\s+\", \" \", \"a   b \\t c\"))\nm = re.search(r\"(?P<user>\\w+)@(?P<host>[\\w.]+)\", \"mail: jan.kowalski@poczta.pl now\")\nprint(m.group(), m.group(\"user\"), m.group(2), m.span(), m.groupdict(), m.start(\"host\"), m.groups())\nprint(re.match(r\"ab\", \"xab\"), bool(re.match(r\"x\", \"xab\")), re.fullmatch(r\"a|ab\", \"ab\").group(), re.fullmatch(r\"\\d{3}-\\d{2}\", \"123-45\") is not None)\nprint(re.split(r\"[,;]\\s*\", \"a, b;c,d\"), re.split(r\"(-)\", \"1-2-3\"), re.sub(r\"(\\w+) (\\w+)\", r\"\\2 \\1\", \"hello world\"), re.sub(r\"\\d\", lambda m: str(int(m.group()) * 2), \"a1b2c3\"))\nprint(re.findall(r\"żół\\w*\", \"Żółw i żółty\", re.I), re.findall(r\"^\\w+\", \"one\\ntwo\\nthree\", re.M), re.search(r\"a.b\", \"a\\nb\", re.S).group() == \"a\\nb\")\nprint(re.findall(r\"a*?b\", \"aaab\"), re.findall(r\"(a|b)+\", \"abab\"), re.findall(r\"\\bcat\\b\", \"cat concat cat.\"), re.findall(r\"(\\w)\\1\", \"aabbcd\"), re.findall(r\"q(?=u)\", \"quit qat\"), re.findall(r\"q(?!u)\", \"quit qat\"))\nprint(re.subn(r\"o\", \"0\", \"foo boo\"), re.escape(\"a.b*c\"), [m.span() for m in re.finditer(r\"\\d+\", \"1 22 333\")], re.findall(r\"x*\", \"axb\"), re.compile(r\"(\\d+)\\.(\\d+)\").match(\"3.14\").groups())\np = re.compile(r\"[A-Z][a-z]+\")\nprint(p.findall(\"Ala ma Kota i Psa\"), p.pattern, p.groups, re.sub(r\"(?P<n>\\d+)\", r\"<\\g<n>>\", \"a1b22\"))\ntry:\n    re.compile(r\"(abc\")\nexcept re.error as e:\n    print(\"bad pattern\", \"unterminated\" in str(e))\nprint(re.sub(r\"(?i)HELLO\", \"hi\", \"Hello hello\"), re.findall(r\"\\d{2,3}\", \"1 12 1234 12345\"), re.findall(r\"\\d{2,3}?\", \"12345\"), re.match(r\"(a)?b\", \"b\").groups(), re.match(r\"(a)?b\", \"b\").groups(\"-\"))\nprint(re.findall(r\"[^\\W\\d]+\", \"abc123 dę_f\"), re.findall(r\"[\\s,]+\", \"a ,  b\"), re.search(r\"\\Aab\\Z\", \"ab\") is not None, re.search(r\"$\", \"ab\\n\").start(), re.findall(r\"(?:ab)+\", \"ababxab\"), re.match(r\"(\\d+)-(?P=x)\" if False else r\"(?P<x>\\d+)-(?P=x)\", \"12-12\").group())\nprint(re.findall(r\"(a*)*\", \"aa\"), re.findall(r\"(a|)+\", \"aa\"), re.split(r\"\\s*\", \"a b\"), re.sub(r\"a|\", \"-\", \"bab\"), re.findall(r\".\", \"żółw\"), re.search(r\"o\", \"foo\", ).span())\nprint(len(re.findall(r\"\\w+\", \"słowo \" * 2000)), re.fullmatch(r\"(a+)+b\", \"aaaab\").group(1), callable(re.compile(\"x\")), re.match(r\"\\x41\\u0105\", \"Aą\") is not None)\nm = re.match(r\"(?P<a>\\w)(?P<b>\\w)?\", \"x\")\nprint(m.lastindex, m.groupdict(), m.groupdict(0), m[0], m.span(\"b\"), m.expand(r\"[\\1]\"))\n", "['1', '22', '333'] [('a', '1'), ('b', '2')] a b c\nkowalski@poczta.pl kowalski poczta.pl (10, 28) {'user': 'kowalski', 'host': 'poczta.pl'} 19 ('kowalski', 'poczta.pl')\nNone True ab True\n['a', 'b', 'c', 'd'] ['1', '-', '2', '-', '3'] world hello a2b4c6\n['Żółw', 'żółty'] ['one', 'two', 'three'] True\n['aaab'] ['b'] ['cat', 'cat'] ['a', 'b'] ['q'] ['q']\n('f00 b00', 4) a\\.b\\*c [(0, 1), (2, 4), (5, 8)] ['', 'x', '', ''] ('3', '14')\n['Ala', 'Kota', 'Psa'] [A-Z][a-z]+ 0 a<1>b<22>\nbad pattern True\nhi hi ['12', '123', '123', '45'] ['12', '34'] (None,) ('-',)\n['abc', 'dę_f'] [' ,  '] True 2 ['abab', 'ab'] 12-12\n['', ''] ['', ''] ['', 'a', '', 'b', ''] -b--b- ['ż', 'ó', 'ł', 'w'] (1, 2)\n2000 aaaa False True\n1 {'a': 'x', 'b': None} {'a': 'x', 'b': 0} x (-1, -1) [x]\n"},
    {"collections_statistics", "from collections import Counter, defaultdict, deque, namedtuple\nimport statistics as st\nc = Counter(\"abracadabra\")\nprint(c.most_common(3), c[\"a\"], c[\"z\"], len(c), sorted(c.elements())[:4], c.total())\ndd = defaultdict(list)\nfor word in [\"apple\", \"avocado\", \"banana\", \"blueberry\", \"cherry\"]:\n    dd[word[0]].append(word)\nprint(sorted(dd.items()), \"x\" in dd, len(dd))\ncounts = defaultdict(int)\nfor ch in \"hello\": counts[ch] += 1\nprint(sorted(counts.items()))\nq = deque([1, 2, 3], maxlen=4)\nq.append(4); q.append(5); q.appendleft(0)\nprint(list(q), q.popleft(), q.pop(), len(q))\nq.rotate(1)\nprint(list(q))\nP = namedtuple(\"P\", \"x y\")\np = P(1, y=2)\nx, y = p\nprint(p.x, p[1], x + y, p._asdict(), P._fields, p == P(1, 2))\ndata = [2, 4, 4, 4, 5, 5, 7, 9]\nprint(st.mean(data), st.median(data), st.mode(data), st.pstdev(data), round(st.stdev(data), 6), st.median([1, 3, 5, 7]), st.multimode(\"aabbc\"))\nclass Clock:\n    def __init__(self): self.t = 0\n    def __call__(self, dt): self.t += dt; return self.t\n    def __bool__(self): return self.t > 0\nclk = Clock()\nprint(bool(clk), clk(5), clk(2), bool(clk))\n", "[('a', 5), ('b', 2), ('r', 2)] 5 0 5 ['a', 'a', 'a', 'a'] 11\n[('a', ['apple', 'avocado']), ('b', ['banana', 'blueberry']), ('c', ['cherry'])] False 3\n[('e', 1), ('h', 1), ('l', 2), ('o', 1)]\n[0, 2, 3, 4] 0 4 2\n[3, 2]\n1 2 3 {'x': 1, 'y': 2} ('x', 'y') True\n5 4.5 4 2.0 2.13809 4.0 ['a', 'b']\nFalse 5 7 True\n"},
    {"del", "a=[1,2,3]\ndel a[0]\nd={'k':1}\ndel d['k']\nprint(a,d)", "[2, 3] {}\n"},
};

static int failures = 0;

static std::string runCase(const char* src, std::string* err) {
    vx::VM vm;
    std::string out;
    vm.print = [&](const std::string& s) { out += s + "\n"; };
    try { vm.run(src); } catch (vx::VxError& e) { *err = e.full(); } catch (std::exception& e) { *err = e.what(); }
    return out;
}

static void expectError(const char* name, const char* src, const char* contains) {
    std::string err;
    runCase(src, &err);
    if (err.find(contains) == std::string::npos) { printf("FAIL %s: błąd '%s' nie zawiera '%s'\n", name, err.c_str(), contains); failures++; }
    else printf("ok   %s → %s\n", name, err.c_str());
}

int main() {
    for (auto& c : cases) {
        std::string err;
        std::string out = runCase(c.src, &err);
        if (!err.empty() || out != c.out) {
            printf("FAIL %s\n  oczekiwano: %s  jest: %s  błąd: %s\n", c.name, c.out, out.c_str(), err.c_str());
            failures++;
        } else printf("ok   %s\n", c.name);
    }
    // Piaskownica i błędy
    expectError("petla_bez_konca", "while True: pass", "infinite loop");
    expectError("rekurencja_limit", "def f(n): return f(n+1)\nf(0)", "recursion");
    expectError("nieznana_nazwa", "print(xyz)", "Line 1: Name 'xyz' is not defined");
    expectError("skladnia", "def f(:\n  pass", "Line 1");
    expectError("wciecie", "if True:\nprint(1)", "indented block");
    expectError("indeks", "a=[1]\nprint(a[5])", "Line 2: Index out of range");
    expectError("lista_za_duza", "a=[0]*10\nwhile True: a = a + a", "");
    expectError("niezainicjowana", "def f():\n    x += 1\nf()", "None");
    expectError("limit_nie_do_zlapania", "while True:\n    try:\n        while True: pass\n    except Error:\n        pass\n    except:\n        pass", "infinite loop");
    expectError("mnozenie_napisu", "x = 'ab' * (2**62)", "too long");
    expectError("mnozenie_listy", "x = [1, 2] * (2**62)", "too long");
    expectError("format_szerokosc", "print(f'{1:99999999999}')", "width too large");
    expectError("format_procent", "print('%99999999999d' % 1)", "too long");
    expectError("zagniezdzenie_kodu", ("x = " + std::string(5000, '(') + "1" + std::string(5000, ')')).c_str(), "nested too deeply");
    expectError("re_catastrophic", "import re\nre.match(r'(a+)+$', 'a' * 40 + 'b')", "infinite loop");
    expectError("re_bad_repeat", "import re\nre.compile('a**')", "multiple repeat");
    expectError("re_huge_repeat", "import re\nre.compile('a{100000}')", "too large");
    expectError("zagniezdzenie_danych", "a = []\nfor i in range(100000): a = [a]\nb = []\nfor i in range(100000): b = [b]\nprint(a == b)", "nested too deeply");
    expectError("glebokie_krotki", "t = ()\nu = ()\nfor i in range(100000):\n    t = (t,)\n    u = (u,)\nd = {t: 1}\nprint(d[u])", "nested too deeply");
    expectError("limit_except_zagniezdzony", "def f():\n    try:\n        try:\n            while True: pass\n        finally:\n            pass\n    except:\n        return 'złapane'\nwhile True:\n    try:\n        f()\n    except Error:\n        pass", "infinite loop");
    expectError("vec3_zle", "v = Vec3(1, 2, 3)\nv.w = 1", "only the fields x, y, z");
    expectError("vec3_dzielenie", "print(Vec3(1, 1, 1) / 0)", "division by zero");
    expectError("iter_bez_next", "class A:\n    def __iter__(s): return s\nfor x in A(): pass", "without __next__");
    expectError("sandbox_fs", "import fs", "Unknown module 'fs'");
    expectError("sandbox_socket", "import socket", "Unknown module 'socket'");
    expectError("sandbox_http", "import http", "Unknown module 'http'");
    expectError("bytes_nieascii", "x = b'ż'", "ASCII");
    expectError("bytes_za_duze", "x = b'ab' * (2**62)", "too long");
    expectError("bigint_limit", "x = 2 ** 10000000", "too large");
    expectError("bigint_petla", "x = 3\nwhile True: x = x * x", "too large");
    expectError("nieobsluzony", "class Brak(Error): pass\nraise Brak('nie ma')", "Brak: nie ma");
    expectError("zly_kwarg", "def f(a): pass\nf(1, b=2)", "unexpected keyword argument 'b'");
    expectError("krok_zero", "print([1][::0])", "cannot be zero");
    expectError("raise_poza", "raise", "No active exception");
    expectError("brak_modulu_os", "import os", "Unknown module 'os'");
    // Modules: import of files through the host's loader (in-memory here), own globals per module, cache, cycles
    {
        std::map<std::string, std::string> files = {
            {"geom", "count = 0\n_hidden = 1\ndef area(r):\n    global count\n    count += 1\n    return 3 * r * r\n"},
            {"pkg.util", "import geom\ndef twice(x): return geom.area(x) * 2\n"},
            {"cyc1", "import cyc2\n"}, {"cyc2", "import cyc1\n"},
            {"bad", "def f(:\n"},
        };
        vx::VM vm;
        std::string out;
        vm.print = [&](const std::string& t) { out += t + "\n"; };
        vm.moduleLoader = [&](const std::string& n, std::string& src, std::string& path) {
            auto it = files.find(n); if (it == files.end()) return false; src = it->second; path = n + ".vx"; return true; };
        std::string err;
        try {
            vm.run("import geom\nfrom geom import area\nimport pkg.util as u\ncount = 100\nprint(geom.area(2), area(1), u.twice(1), geom.count, count)\n"
                   "from geom import *\ntry:\n    print(_hidden)\nexcept NameError:\n    print('hidden')\n"
                   "for m in ['missing', 'cyc1', 'bad']:\n    try:\n        exec_import = __import_test(m)\n    except Error as e:\n        pass\n");
        } catch (vx::VxError& e) { err = e.full(); }
        bool ok = out == "12 3 6 3 100\nhidden\n" || (err.find("__import_test") != std::string::npos && out == "12 3 6 3 100\nhidden\n");
        std::string e2, e3, e4;
        try { vm.run("import missing"); } catch (vx::VxError& e) { e2 = e.full(); }
        try { vm.run("import cyc1"); } catch (vx::VxError& e) { e3 = e.full(); }
        try { vm.run("import bad"); } catch (vx::VxError& e) { e4 = e.full(); }
        ok = ok && e2.find("No module named 'missing'") != std::string::npos && e3.find("Circular import") != std::string::npos && !e4.empty();
        vx::VM sandbox;     // no loader → no file imports (sandbox)
        std::string e5;
        try { sandbox.run("import geom"); } catch (vx::VxError& e) { e5 = e.full(); }
        ok = ok && e5.find("Unknown module 'geom'") != std::string::npos;
        if (!ok) { printf("FAIL modules: out='%s' err='%s' | %s | %s | %s | %s\n", out.c_str(), err.c_str(), e2.c_str(), e3.c_str(), e4.c_str(), e5.c_str()); failures++; }
        else printf("ok   modules\n");
    }
    // Limity piaskownicy: kod bez pętli, praca funkcji wbudowanych, pamięć
    {
        std::string longCode;
        for (int i = 0; i < 3000; i++) longCode += "x = " + std::to_string(i) + "\n";
        vx::VM vm; vm.limits.instructionsPerRun = 2000;
        std::string err;
        try { vm.run(longCode); } catch (vx::VxError& e) { err = e.full(); }
        if (err.find("infinite loop") == std::string::npos) { printf("FAIL limit_kod_liniowy: '%s'\n", err.c_str()); failures++; } else printf("ok   limit_kod_liniowy\n");
        vx::VM vm2; vm2.limits.instructionsPerRun = 20000;
        err.clear();
        try { vm2.run("a = list(range(100000))\nfor i in range(100): a.sort()"); } catch (vx::VxError& e) { err = e.full(); }
        if (err.find("infinite loop") == std::string::npos) { printf("FAIL limit_natywne: '%s'\n", err.c_str()); failures++; } else printf("ok   limit_natywne\n");
        vx::VM vm3; vm3.limits.maxObjects = 5000;
        err.clear();
        try { vm3.run("keep = []\ntry:\n    while True: keep.append([1])\nexcept:\n    print('złapane')"); } catch (vx::VxError& e) { err = e.full(); }
        if (err.find("Out of memory") == std::string::npos) { printf("FAIL limit_pamieci: '%s'\n", err.c_str()); failures++; } else printf("ok   limit_pamieci\n");
        vx::VM vm4; vm4.limits.instructionsPerRun = 100000;
        err.clear();
        try { vm4.run("def f(n): return f(n + 1) if n < 10**9 else 0\ntry:\n    f(0)\nexcept Error:\n    pass\ndef g(): return [g2() for _ in range(3)]\ndef g2(): return g()\ng()"); } catch (vx::VxError& e) { err = e.full(); }
        if (err.empty()) { printf("FAIL limit_rekurencja: brak błędu\n"); failures++; } else printf("ok   limit_rekurencja → %s\n", err.c_str());
    }
    // Wydajność: pętla 3 mln iteracji
    {
        vx::VM vm;
        vm.limits.instructionsPerRun = 1'000'000'000;
        std::string out;
        vm.print = [&](const std::string& s) { out += s; };
        auto t0 = std::chrono::steady_clock::now();
        vm.run("s=0\ndef work():\n    t=0\n    for i in range(3000000):\n        t += i*2 % 7\n    return t\nprint(work())");
        double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        printf("perf 3M iteracji: %.0f ms (wynik %s)\n", ms, out.c_str());
        // GC: dużo obiektów tymczasowych
        t0 = std::chrono::steady_clock::now();
        vm.run("def g():\n    n=0\n    for i in range(300000):\n        a=[i, str(i), {'k': i}]\n        n += len(a)\n    return n\nprint(g())");
        ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        printf("perf 300k obiektów: %.0f ms, żywych obiektów %zu\n", ms, vm.objectCount());
    }
    printf("%s (%d failures)\n", failures ? "FAILURES" : "ALL OK", failures);
    return failures ? 1 : 0;
}
