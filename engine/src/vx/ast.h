// Drzewo składni VX (z niego powstaje kod bajtowy; skrypty wizualne też budują to drzewo).
#pragma once

#include <memory>
#include <string>
#include <vector>

namespace vx {

enum class EK {
    Num, Str, FStr, Name, Nil, True, False, List, Tuple, Dict, Unary, Bin, And, Or, Compare, Call, Index, Slice,
    Attr, Cond, Lambda, ListComp, DictComp, Set, Yield, YieldFrom, Bytes, Bind
};

struct Expr;
using EP = std::unique_ptr<Expr>;

struct Param { std::string name; EP def; int star = 0; };   // star: 1 = *args, 2 = **kwargs
struct Stmt;
using SP = std::unique_ptr<Stmt>;
using Block = std::vector<SP>;

struct Expr {
    EK k;
    int line;
    double num = 0;
    bool isFloat = false;
    std::string s;                  // napis, nazwa, operator, nazwa atrybutu
    std::vector<EP> items;          // elementy, argumenty, wartości słownika (klucze w items2)
    std::vector<EP> items2;
    std::vector<std::string> ops;   // porównania łańcuchowe; nazwy argumentów nazwanych
    std::vector<std::string> fmts;  // f-string: formaty części (dla części tekstowych pusty i items[i]==null)
    std::vector<std::string> texts; // f-string: tekst przed częścią
    EP a, b, c;                     // operandy / obiekt / indeks / warunek
    std::vector<Param> params;      // lambda
    EP starArgs, starKw;            // wywołanie f(*lista, **słownik); wycinek: krok w starArgs
    Expr(EK kind, int l) : k(kind), line(l) {}
};

enum class SK { Expr, Assign, Aug, If, While, For, Def, Class, Return, Break, Continue, Pass, Global, Import, Del, Try, Raise, Assert };

struct Stmt {
    SK k;
    int line;
    EP e, v;                                 // wyrażenie / cel / wartość
    std::vector<EP> targets;                 // przypisanie łańcuchowe a = b = 1
    std::string op, name, alias;
    std::vector<std::string> names;
    std::vector<std::pair<EP, Block>> conds; // if/elif; try: klauzule except (typ albo null, blok), nazwy w names
    Block body, orelse, fin;                 // fin: blok finally
    std::vector<EP> decos;                   // dekoratory @…
    std::vector<Param> params;
    Stmt(SK kind, int l) : k(kind), line(l) {}
};

/** Parser języka VX. */
Block parseVx(const std::string& src);

}  // namespace vx
