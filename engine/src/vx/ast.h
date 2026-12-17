// Drzewo składni VX. Wszystkie składnie (VX/Python, Verse, C-podobna, węzły) budują to samo drzewo.
#pragma once

#include <memory>
#include <string>
#include <vector>

namespace vx {

enum class EK {
    Num, Str, FStr, Name, Nil, True, False, List, Tuple, Dict, Unary, Bin, And, Or, Compare, Call, Index, Slice,
    Attr, Cond, Lambda, ListComp, DictComp
};

struct Expr;
using EP = std::unique_ptr<Expr>;

struct Param { std::string name; EP def; };
struct Stmt;
using SP = std::unique_ptr<Stmt>;
using Block = std::vector<SP>;

struct Expr {
    EK k;
    int line;
    double num = 0;
    std::string s;                  // napis, nazwa, operator, nazwa atrybutu
    std::vector<EP> items;          // elementy, argumenty, wartości słownika (klucze w items2)
    std::vector<EP> items2;
    std::vector<std::string> ops;   // porównania łańcuchowe; nazwy argumentów nazwanych
    std::vector<std::string> fmts;  // f-string: formaty części (dla części tekstowych pusty i items[i]==null)
    std::vector<std::string> texts; // f-string: tekst przed częścią
    EP a, b, c;                     // operandy / obiekt / indeks / warunek
    std::vector<Param> params;      // lambda
    Expr(EK kind, int l) : k(kind), line(l) {}
};

enum class SK { Expr, Assign, Aug, If, While, For, Def, Class, Return, Break, Continue, Pass, Global, Import, Del, Try, Raise };

struct Stmt {
    SK k;
    int line;
    EP e, v;                                 // wyrażenie / cel / wartość
    std::vector<EP> targets;                 // przypisanie łańcuchowe a = b = 1
    std::string op, name, alias;
    std::vector<std::string> names;
    std::vector<std::pair<EP, Block>> conds; // if/elif
    Block body, orelse;
    std::vector<Param> params;
    Stmt(SK kind, int l) : k(kind), line(l) {}
};

/** Parser składni VX (Python). */
Block parseVx(const std::string& src);
/** Parser składni Verse (Unreal): name := value, name(x:int):int =, if (c):, for (X : list): */
Block parseVerse(const std::string& src);
/** Parser składni C-podobnej (C++/C#): klasy, funkcje z typami, nawiasy klamrowe, średniki. */
Block parseCLike(const std::string& src);
/** Verse → tekst VX (do podglądu w edytorze). */
std::string verseToVx(const std::string& src);
/** 0 = VX, 1 = C-podobna, 2 = Verse. */
int detectLang(const std::string& src);

}  // namespace vx
