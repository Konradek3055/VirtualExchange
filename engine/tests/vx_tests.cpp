// Testy języka VX: każdy przypadek to skrypt i oczekiwany wynik print().
#include <chrono>
#include <cstdio>
#include <string>
#include <vector>

#include "../src/vx/vx.h"

struct Case { const char* name; const char* src; const char* out; };

static std::vector<Case> cases = {
    {"liczby", "print(1+2*3, 7//2, -7//2, 7%3, -7%3, 2**10, 10/4)", "7 3 -4 1 2 1024 2.5\n"},
    {"napisy", "s='Zażółć'\nprint(len(s), s.upper(), s[0], s[-1], s[1:3], 'ab'*3)", "6 ZAżółć Z ć aż ababab\n"},
    {"fstring", "x=3.14159\nn=42\nprint(f'{x:.2f} {n:5d}|{n:<4}|{\"a\"} {n*2} {1234567:,}')", "3.14    42|42  |a 84 1,234,567\n"},
    {"listy", "a=[3,1,2]\na.append(5)\na.sort()\nprint(a, a[1:], len(a), a.pop(), a, 2 in a)", "[1, 2, 3] [2, 3, 5] 4 5 [1, 2, 3] True\n"},
    {"slowniki", "d={'a':1,'b':2}\nd['c']=3\nfor k,v in d.items(): print(k,v)\nprint(d.get('x', 9), list(d.keys()))", "a 1\nb 2\nc 3\n9 ['a', 'b', 'c']\n"},
    {"funkcje", "def f(a, b=10, *, c=1):\n    return a+b+c\nprint(f(1), f(1,2), f(1, c=5), f(a=2, b=3))", "12 4 16 6\n"},
    {"rekurencja", "def fib(n): return n if n<2 else fib(n-1)+fib(n-2)\nprint(fib(20))", "6765\n"},
    {"domkniecia", "def licznik():\n    n=0\n    def inc():\n        nonlocal n\n        n+=1\n        return n\n    return inc\nc=licznik()\nc();c()\nprint(c())", "3\n"},
    {"klasy", "class A:\n    def __init__(self, x): self.x = x\n    def get(self): return self.x\nclass B(A):\n    def __init__(self, x):\n        super().__init__(x*2)\n    def get(self): return super().get()+1\nb=B(5)\nprint(b.get(), b.x, isinstance(b, A))", "11 10 True\n"},
    {"wektor", "class V:\n    def __init__(s,x,y): s.x=x; s.y=y\n    def __add__(s,o): return V(s.x+o.x,s.y+o.y)\n    def __mul__(s,k): return V(s.x*k,s.y*k)\n    def __str__(s): return f'V({s.x}, {s.y})'\nprint(V(1,2)+V(3,4)*2)", "V(7, 10)\n"},
    {"listowe", "print([x*x for x in range(6) if x%2==0], {k: k*2 for k in 'ab'})", "[0, 4, 16] {'a': 'aa', 'b': 'bb'}\n"},
    {"petle", "s=0\nfor i in range(10):\n    if i==3: continue\n    if i==8: break\n    s+=i\nwhile s>10: s-=7\nprint(s)", "4\n"},
    {"rozpakowanie", "a,b=1,2\na,b=b,a\n(c,d),e=[3,4],5\nprint(a,b,c,d,e)", "2 1 3 4 5\n"},
    {"wyjatki", "try:\n    x=1/0\nexcept ZeroDivisionError as e:\n    print('blad', e)\ntry:\n    raise ValueError('zle')\nexcept Exception as e:\n    print(e)", "blad Dzielenie przez zero\nzle\n"},
    {"import", "import math\nfrom random import randint\nprint(math.floor(math.pi*100), round(math.sqrt(2), 3), 1 <= randint(1,6) <= 6)", "314 1.414 True\n"},
    {"lambda", "p=[('b',2),('a',3),('c',1)]\nprint(sorted(p, key=lambda t: t[1]), max(p, key=lambda t: t[1])[0])", "[('c', 1), ('b', 2), ('a', 3)] a\n"},
    {"globalne", "x=1\ndef f():\n    global x\n    x+=1\nf();f()\nprint(x)", "3\n"},
    {"porownania", "x=5\nprint(1<x<10, 1<x<3, x==5.0, 'a'<'b', [1,2]==[1,2], None is None)", "True False True True True True\n"},
    {"ternary", "print('tak' if 2>1 else 'nie', [1,2][0] or 9, 0 or 'x', 1 and 2)", "tak 1 x 2\n"},
    {"zip_enum", "for i,(a,b) in enumerate(zip('xy',[1,2])): print(i,a,b)", "0 x 1\n1 y 2\n"},
    {"str_metody", "print(' a,b ,c '.strip().split(','), '-'.join(['1','2']), 'abc'.replace('b','X'), 'Ala'.startswith('A'), '%d i %.1f' % (3, 2.25))", "['a', 'b ', 'c'] 1-2 aXc True 3 i 2.2\n"},
    {"wycinek_przypisanie", "a=[1,2,3,4]\na[1:3]=[9]\na[:]=[x for x in a if x>1]\nprint(a)", "[9, 4]\n"},
    {"wyjatki_klasy", "def f(x):\n    try:\n        return [1,2][x]\n    except KeyError:\n        return 'k'\n    except (IndexError, TypeError) as e:\n        return type(e).__name__ + ':' + e.message[:6]\nprint(f(0), f(5), f('a'))", "1 IndexError:Indeks TypeError:indeks\n"},
    {"wyjatki_wlasne", "class BrakAmunicji(Error):\n    pass\ntry:\n    raise BrakAmunicji('pusto')\nexcept ValueError:\n    print('zle')\nexcept Error as e:\n    print('ok', e, isinstance(e, BrakAmunicji))", "ok pusto True\n"},
    {"finally", "log=[]\ndef f(x):\n    try:\n        if x: raise ValueError('x')\n        return 'ok'\n    except ValueError:\n        log.append('ex')\n        return 'bl'\n    finally:\n        log.append('fin')\nprint(f(0), f(1), log)", "ok bl ['fin', 'ex', 'fin']\n"},
    {"finally_petla", "n=[]\nfor i in range(3):\n    try:\n        if i==1: continue\n        if i==2: break\n        n.append(i)\n    finally:\n        n.append('f')\nprint(n)\ntry:\n    x=1/0\nexcept ZeroDivisionError:\n    pass\nprint('po')", "[0, 'f', 'f', 'f']\npo\n"},
    {"reraise", "def f():\n    try:\n        raise KeyError('k')\n    except KeyError:\n        raise\ntry:\n    f()\nexcept Error as e:\n    print(type(e).__name__, e)\ntry:\n    try:\n        raise 'tekst'\n    finally:\n        print('sprzątanie')\nexcept Error as e:\n    print(e)", "KeyError k\nsprzątanie\ntekst\n"},
    {"try_else", "try:\n    x=1\nexcept Error:\n    print('nie')\nelse:\n    print('else', x)", "else 1\n"},
    {"dekoratory", "def dwa_razy(f):\n    def w(*a, **k):\n        return f(*a, **k) * 2\n    return w\n@dwa_razy\ndef suma(a, b=1):\n    return a + b\nprint(suma(3), suma(3, b=4), suma.__class__ if False else 'ok')", "8 14 ok\n"},
    {"args_kwargs", "def f(a, *reszta, x=0, **opcje):\n    return a, reszta, x, sorted(opcje.items())\nprint(f(1))\nprint(f(1, 2, 3, x=5, k='v'))\nl=[7,8]\nd={'x': 1, 'z': 2}\nprint(f(*l, **d))", "(1, (), 0, [])\n(1, (2, 3), 5, [('k', 'v')])\n(7, (8,), 1, [('z', 2)])\n"},
    {"wycinki_krok", "a=list(range(10))\nprint(a[::2], a[::-1][:3], a[8:2:-3], 'Zażółć'[::-1], a[-3:])", "[0, 2, 4, 6, 8] [9, 8, 7] [8, 5] ćłóżaZ [7, 8, 9]\n"},
    {"bitowe", "x = 0b0 if False else 5\nflagi = 1 | 4\nflagi |= 8\nprint(5 & 3, 5 | 3, 5 ^ 3, ~5, 1 << 4, 256 >> 2, flagi, flagi & 4 != 0)", "1 7 6 -6 16 64 13 True\n"},
    {"zbiory", "s = {3, 1, 3, 2}\ns.add(5); s.discard(1)\nt = set([2, 9])\nprint(s, len(s), 2 in s, s | t, s & t, s - t, s ^ t)\nodw = set()\nodw.add((1, 2))\nprint((1, 2) in odw, {x % 3 for x in range(10)}, isinstance(s, set), type(s).__name__ if False else 'z')", "{3, 2, 5} 3 True {3, 2, 5, 9} {2} {3, 5} {3, 5, 9}\nTrue {0, 1, 2} True z\n"},
    {"zdarzenia", "@on('moneta')\ndef zbierz(ile, kto='gracz'):\n    print('moneta', ile, kto)\non('moneta', lambda ile, kto='x': print('licznik', ile))\nprint(send('moneta', 5), send('brak'))\noff('moneta', zbierz)\nsend('moneta', 1, kto='bot')", "moneta 5 gracz\nlicznik 5\n2 0\nlicznik 1\n"},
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
    expectError("petla_bez_konca", "while True: pass", "nieskończona pętla");
    expectError("rekurencja_limit", "def f(n): return f(n+1)\nf(0)", "rekurencja");
    expectError("nieznana_nazwa", "print(xyz)", "Linia 1: Nazwa 'xyz' nie istnieje");
    expectError("skladnia", "def f(:\n  pass", "Linia 1");
    expectError("wciecie", "if True:\nprint(1)", "wcięcia");
    expectError("indeks", "a=[1]\nprint(a[5])", "Linia 2: Indeks poza zakresem");
    expectError("lista_za_duza", "a=[0]*10\nwhile True: a = a + a", "");
    expectError("nieobsluzony", "class Brak(Error): pass\nraise Brak('nie ma')", "Brak: nie ma");
    expectError("zly_kwarg", "def f(a): pass\nf(1, b=2)", "nie ma parametru 'b'");
    expectError("krok_zero", "print([1][::0])", "nie może być zerem");
    expectError("raise_poza", "raise", "tylko w bloku except");
    expectError("brak_modulu_os", "import os", "Nieznany moduł 'os'");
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
    printf("%s (%d błędów)\n", failures ? "BŁĘDY" : "WSZYSTKO OK", failures);
    return failures ? 1 : 0;
}
