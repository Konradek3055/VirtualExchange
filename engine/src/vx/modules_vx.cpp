// Standard modules written in VX itself (pure computation, every profile). Installed on first import.
#include <cstring>

#include "vx.h"

namespace vx {

ObjFunc* compile(VM& vm, const std::string& src, const std::string& name);

namespace {

const char* COLLECTIONS = R"VX(
class Counter:
    def __init__(self, items=None):
        self._d = {}
        if items is not None:
            self.update(items)
    def update(self, items):
        if isinstance(items, dict) or isinstance(items, Counter):
            for k in items.keys():
                self._d[k] = self._d.get(k, 0) + items[k]
        else:
            for x in items:
                self._d[x] = self._d.get(x, 0) + 1
    def __getitem__(self, k): return self._d.get(k, 0)
    def __setitem__(self, k, v): self._d[k] = v
    def __delitem__(self, k): del self._d[k]
    def __contains__(self, k): return k in self._d
    def __len__(self): return len(self._d)
    def __iter__(self): return iter(list(self._d.keys()))
    def keys(self): return self._d.keys()
    def values(self): return self._d.values()
    def items(self): return self._d.items()
    def get(self, k, default=None): return self._d.get(k, default)
    def total(self): return sum(self._d.values())
    def most_common(self, n=None):
        pairs = sorted(self._d.items(), key=lambda kv: -kv[1])
        return pairs if n is None else pairs[:n]
    def elements(self):
        out = []
        for k, v in self._d.items():
            for i in range(v):
                out.append(k)
        return out
    def __eq__(self, other): return isinstance(other, Counter) and self._d == other._d
    def __str__(self): return "Counter(" + str(dict(self.most_common())) + ")"

class defaultdict:
    def __init__(self, default_factory=None, items=None):
        self.default_factory = default_factory
        self._d = dict(items) if items is not None else {}
    def __getitem__(self, k):
        if k in self._d:
            return self._d[k]
        if self.default_factory is None:
            raise KeyError(k)
        v = self.default_factory()
        self._d[k] = v
        return v
    def __setitem__(self, k, v): self._d[k] = v
    def __delitem__(self, k): del self._d[k]
    def __contains__(self, k): return k in self._d
    def __len__(self): return len(self._d)
    def __iter__(self): return iter(list(self._d.keys()))
    def keys(self): return self._d.keys()
    def values(self): return self._d.values()
    def items(self): return self._d.items()
    def get(self, k, default=None): return self._d.get(k, default)
    def setdefault(self, k, v=None): return self._d.setdefault(k, v)
    def pop(self, k, *default): return self._d.pop(k, *default)
    def __eq__(self, other): return isinstance(other, defaultdict) and self._d == other._d
    def __str__(self): return "defaultdict(" + str(self.default_factory) + ", " + str(self._d) + ")"

class deque:
    def __init__(self, items=None, maxlen=None):
        self.maxlen = maxlen
        self._l = []
        if items is not None:
            for x in items:
                self.append(x)
    def append(self, x):
        self._l.append(x)
        if self.maxlen is not None and len(self._l) > self.maxlen:
            self._l.pop(0)
    def appendleft(self, x):
        self._l.insert(0, x)
        if self.maxlen is not None and len(self._l) > self.maxlen:
            self._l.pop()
    def pop(self):
        if not self._l: raise IndexError("pop from an empty deque")
        return self._l.pop()
    def popleft(self):
        if not self._l: raise IndexError("pop from an empty deque")
        return self._l.pop(0)
    def extend(self, items):
        for x in items: self.append(x)
    def extendleft(self, items):
        for x in items: self.appendleft(x)
    def rotate(self, n=1):
        if self._l:
            n = n % len(self._l)
            self._l = self._l[-n:] + self._l[:-n] if n else self._l
    def clear(self): self._l = []
    def __len__(self): return len(self._l)
    def __getitem__(self, i): return self._l[i]
    def __setitem__(self, i, v): self._l[i] = v
    def __iter__(self): return iter(list(self._l))
    def __contains__(self, x): return x in self._l
    def __eq__(self, other): return isinstance(other, deque) and self._l == other._l
    def __str__(self): return "deque(" + str(self._l) + ")"

def namedtuple(typename, field_names):
    if isinstance(field_names, str):
        field_names = field_names.replace(",", " ").split()
    fields = tuple(field_names)
    class _NT:
        __match_args__ = fields
        def __init__(self, *args, **kw):
            if len(args) > len(fields): raise TypeError(typename + " takes " + str(len(fields)) + " arguments")
            for i, f in enumerate(fields):
                if i < len(args): setattr(self, f, args[i])
                elif f in kw: setattr(self, f, kw[f])
                else: raise TypeError(typename + " missing argument '" + f + "'")
        def __getitem__(self, i): return getattr(self, fields[i])
        def __len__(self): return len(fields)
        def __iter__(self): return iter([getattr(self, f) for f in fields])
        def __eq__(self, other): return isinstance(other, _NT) and list(self) == list(other)
        def _asdict(self): return {f: getattr(self, f) for f in fields}
        def __str__(self): return typename + "(" + ", ".join([f + "=" + repr(getattr(self, f)) for f in fields]) + ")"
    _NT._fields = fields
    return _NT
)VX";

const char* STATISTICS = R"VX(
import math

class StatisticsError(ValueError): pass

def _data(data):
    d = list(data)
    if not d: raise StatisticsError("no data points")
    return d

def mean(data):
    d = _data(data)
    s = sum(d)
    if all([isinstance(x, int) for x in d]) and s % len(d) == 0:
        return s // len(d)          # exact integer mean stays an int (like Python)
    return s / len(d)

def fmean(data):
    return float(mean(data))

def median(data):
    d = sorted(_data(data))
    n = len(d)
    if n % 2 == 1: return d[n // 2]
    return (d[n // 2 - 1] + d[n // 2]) / 2

def median_low(data):
    d = sorted(_data(data))
    return d[(len(d) - 1) // 2]

def median_high(data):
    d = sorted(_data(data))
    return d[len(d) // 2]

def mode(data):
    d = _data(data)
    counts = {}
    best = None
    for x in d:
        counts[x] = counts.get(x, 0) + 1
        if best is None or counts[x] > counts[best]: best = x
    return best

def multimode(data):
    d = list(data)
    counts = {}
    for x in d: counts[x] = counts.get(x, 0) + 1
    if not counts: return []
    top = max(counts.values())
    return [k for k, v in counts.items() if v == top]

def _ss(d, c):
    return sum([(x - c) ** 2 for x in d])

def pvariance(data, mu=None):
    d = _data(data)
    c = mean(d) if mu is None else mu
    return _ss(d, c) / len(d)

def variance(data, xbar=None):
    d = list(data)
    if len(d) < 2: raise StatisticsError("variance requires at least two data points")
    c = mean(d) if xbar is None else xbar
    return _ss(d, c) / (len(d) - 1)

def pstdev(data, mu=None):
    return math.sqrt(pvariance(data, mu))

def stdev(data, xbar=None):
    return math.sqrt(variance(data, xbar))
)VX";

const char* RE = R"VX(
I = IGNORECASE = 2
M = MULTILINE = 8
S = DOTALL = 16

class error(Error): pass

PatternError = error

class Match:
    def __init__(self, pattern, string, spans, pos, endpos):
        self.re = pattern
        self.string = string
        self._spans = spans
        self.pos = pos
        self.endpos = endpos
        last = None
        for g in range(1, len(spans) // 2):
            if spans[2 * g] >= 0:
                last = g
        self.lastindex = last
    def _idx(self, g):
        if isinstance(g, str):
            if g not in self.re.groupindex:
                raise IndexError("no such group")
            return self.re.groupindex[g]
        if g < 0 or g > self.re.groups:
            raise IndexError("no such group")
        return g
    def group(self, *gs):
        if not gs:
            gs = (0,)
        out = []
        for g in gs:
            i = self._idx(g)
            s, e = self._spans[2 * i], self._spans[2 * i + 1]
            out.append(None if s < 0 or e < 0 else self.string[s:e])
        return out[0] if len(out) == 1 else tuple(out)
    def __getitem__(self, g):
        return self.group(g)
    def groups(self, default=None):
        return tuple([self.group(i) if self._spans[2 * i] >= 0 else default for i in range(1, self.re.groups + 1)])
    def groupdict(self, default=None):
        return {k: (self.group(v) if self._spans[2 * v] >= 0 else default) for k, v in self.re.groupindex.items()}
    def start(self, g=0):
        return self._spans[2 * self._idx(g)]
    def end(self, g=0):
        return self._spans[2 * self._idx(g) + 1]
    def span(self, g=0):
        return (self.start(g), self.end(g))
    def expand(self, template):
        return _expand(self, template)
    def __bool__(self):
        return True
    def __str__(self):
        return "<re.Match object; span=" + str(self.span()) + ", match=" + repr(self.group()) + ">"

class Pattern:
    def __init__(self, pattern, flags=0):
        self.pattern = pattern
        self.flags = flags
        try:
            info = __re_info(pattern, flags)
        except ValueError as e:
            raise error(str(e))
        self.groups = info[0]
        self.groupindex = info[1]
    def _run(self, string, pos, endpos, mode):
        spans = __re_exec(self.pattern, self.flags, string, pos, endpos, mode)
        if spans is None:
            return None
        return Match(self, string, spans, pos, len(string) if endpos is None else endpos)
    def match(self, string, pos=0, endpos=None):
        return self._run(string, pos, endpos, 0)
    def search(self, string, pos=0, endpos=None):
        return self._run(string, pos, endpos, 1)
    def fullmatch(self, string, pos=0, endpos=None):
        return self._run(string, pos, endpos, 2)
    def finditer(self, string, pos=0, endpos=None):
        n = len(string)
        while pos <= n:
            m = self._run(string, pos, endpos, 1)
            if m is None:
                return
            yield m
            pos = m.end() + 1 if m.end() == m.start() else m.end()
    def findall(self, string, pos=0, endpos=None):
        out = []
        for m in self.finditer(string, pos, endpos):
            if self.groups == 0:
                out.append(m.group())
            elif self.groups == 1:
                g = m.group(1)
                out.append("" if g is None else g)
            else:
                out.append(tuple(["" if g is None else g for g in m.groups()]))
        return out
    def sub(self, repl, string, count=0):
        return self.subn(repl, string, count)[0]
    def subn(self, repl, string, count=0):
        out = []
        last = 0
        n = 0
        for m in self.finditer(string):
            if count and n >= count:
                break
            out.append(string[last:m.start()])
            out.append(repl(m) if callable(repl) else _expand(m, repl))
            last = m.end()
            n += 1
        out.append(string[last:])
        return ("".join(out), n)
    def split(self, string, maxsplit=0):
        out = []
        last = 0
        n = 0
        for m in self.finditer(string):
            if maxsplit and n >= maxsplit:
                break
            out.append(string[last:m.start()])
            for g in range(1, self.groups + 1):
                out.append(m.group(g))
            last = m.end()
            n += 1
        out.append(string[last:])
        return out
    def __str__(self):
        return "re.compile(" + repr(self.pattern) + ")"

def _expand(m, template):
    out = []
    i = 0
    n = len(template)
    while i < n:
        c = template[i]
        if c == "\\" and i + 1 < n:
            d = template[i + 1]
            if d.isdigit():
                j = i + 1
                while j < n and template[j].isdigit() and j < i + 3:
                    j += 1
                g = m.group(int(template[i + 1:j]))
                out.append("" if g is None else g)
                i = j
                continue
            if d == "g" and i + 2 < n and template[i + 2] == "<":
                j = template.find(">", i)
                name = template[i + 3:j]
                g = m.group(int(name) if name.isdigit() else name)
                out.append("" if g is None else g)
                i = j + 1
                continue
            esc = {"n": "\n", "t": "\t", "r": "\r", "\\": "\\"}
            out.append(esc.get(d, "\\" + d))
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)

def compile(pattern, flags=0):
    if isinstance(pattern, Pattern):
        return pattern
    return Pattern(pattern, flags)

def match(pattern, string, flags=0):
    return compile(pattern, flags).match(string)
def search(pattern, string, flags=0):
    return compile(pattern, flags).search(string)
def fullmatch(pattern, string, flags=0):
    return compile(pattern, flags).fullmatch(string)
def findall(pattern, string, flags=0):
    return compile(pattern, flags).findall(string)
def finditer(pattern, string, flags=0):
    return compile(pattern, flags).finditer(string)
def sub(pattern, repl, string, count=0, flags=0):
    return compile(pattern, flags).sub(repl, string, count)
def subn(pattern, repl, string, count=0, flags=0):
    return compile(pattern, flags).subn(repl, string, count)
def split(pattern, string, maxsplit=0, flags=0):
    return compile(pattern, flags).split(string, maxsplit)
def escape(s):
    out = []
    for c in s:
        if c.isalnum() or c == "_":
            out.append(c)
        else:
            out.append("\\" + c)
    return "".join(out)
)VX";

// datetime: split into pieces below 16 KB (MSVC limit for one string literal)
const char* DATETIME =
R"VX(MINYEAR = 1
MAXYEAR = 9999

_DIM = [0, 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31]
_DBM = [0, 0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334]
_DAYNAMES = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
_MONTHNAMES = ["", "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"]

def _tn(o):
    t = type(o)
    return t if isinstance(t, str) else t.__name__

def _is_leap(y):
    return y % 4 == 0 and (y % 100 != 0 or y % 400 == 0)

def _days_in_month(y, m):
    return 29 if m == 2 and _is_leap(y) else _DIM[m]

def _days_before_year(y):
    y -= 1
    return y * 365 + y // 4 - y // 100 + y // 400

def _ymd2ord(y, m, d):
    return _days_before_year(y) + _DBM[m] + (1 if m > 2 and _is_leap(y) else 0) + d

def _ord2ymd(n):
    n -= 1
    n400, n = divmod(n, 146097)
    year = n400 * 400 + 1
    n100, n = divmod(n, 36524)
    n4, n = divmod(n, 1461)
    n1, n = divmod(n, 365)
    year += n100 * 100 + n4 * 4 + n1
    if n1 == 4 or n100 == 4:
        return year - 1, 12, 31
    leap = n1 == 3 and (n4 != 24 or n100 == 3)
    month = (n + 50) >> 5
    preceding = _DBM[month] + (1 if month > 2 and leap else 0)
    if preceding > n:
        month -= 1
        preceding -= _DIM[month] + (1 if month == 2 and leap else 0)
    return year, month, n - preceding + 1

def _check_date(y, m, d):
    for v, n in ((y, "year"), (m, "month"), (d, "day")):
        if not isinstance(v, int):
            raise TypeError("'" + _tn(v) + "' object cannot be interpreted as an integer")
    if y < MINYEAR or y > MAXYEAR:
        raise ValueError("year " + str(y) + " is out of range")
    if m < 1 or m > 12:
        raise ValueError("month must be in 1..12")
    if d < 1 or d > _days_in_month(y, m):
        raise ValueError("day is out of range for month")

def _check_time(h, mi, s, us):
    if h < 0 or h > 23:
        raise ValueError("hour must be in 0..23")
    if mi < 0 or mi > 59:
        raise ValueError("minute must be in 0..59")
    if s < 0 or s > 59:
        raise ValueError("second must be in 0..59")
    if us < 0 or us > 999999:
        raise ValueError("microsecond must be in 0..999999")

def _cmp(a, b):
    return 0 if a == b else (1 if a > b else -1)

def _p2(n):
    return ("0" if n < 10 else "") + str(n)

def _pad(n, w):
    s = str(n)
    return "0" * (w - len(s)) + s

class timedelta:
    def __init__(self, days=0, seconds=0, microseconds=0, milliseconds=0, minutes=0, hours=0, weeks=0):
        total = days * 86400000000 + seconds * 1000000 + microseconds + milliseconds * 1000 + minutes * 60000000 + hours * 3600000000 + weeks * 604800000000
        total = round(total)
        d, rest = divmod(total, 86400000000)
        s, us = divmod(rest, 1000000)
        if abs(d) > 999999999:
            raise OverflowError("days=" + str(d) + "; must have magnitude <= 999999999")
        self.days = int(d)
        self.seconds = int(s)
        self.microseconds = int(us)
    def _us(self):
        return (self.days * 86400 + self.seconds) * 1000000 + self.microseconds
    def total_seconds(self):
        return self._us() / 1000000
    def __add__(self, o):
        if isinstance(o, timedelta):
            return timedelta(microseconds=self._us() + o._us())
        return NotImplemented
    def __radd__(self, o):
        return self.__add__(o)
    def __sub__(self, o):
        if isinstance(o, timedelta):
            return timedelta(microseconds=self._us() - o._us())
        return NotImplemented
    def __neg__(self):
        return timedelta(microseconds=-self._us())
    def __pos__(self):
        return self
    def __abs__(self):
        return -self if self.days < 0 else self
    def __mul__(self, k):
        if isinstance(k, int) or isinstance(k, float):
            return timedelta(microseconds=self._us() * k)
        return NotImplemented
    def __rmul__(self, k):
        return self.__mul__(k)
    def __truediv__(self, o):
        if isinstance(o, timedelta):
            return self._us() / o._us()
        return timedelta(microseconds=self._us() / o)
    def __floordiv__(self, o):
        if isinstance(o, timedelta):
            return self._us() // o._us()
        return timedelta(microseconds=self._us() // o)
    def __mod__(self, o):
        return timedelta(microseconds=self._us() % o._us())
    def __eq__(self, o):
        return isinstance(o, timedelta) and self._us() == o._us()
    def __lt__(self, o):
        if not isinstance(o, timedelta):
            raise TypeError("'<' not supported between instances of 'timedelta' and '" + _tn(o) + "'")
        return self._us() < o._us()
    def __hash__(self):
        return hash(self._us())
    def __bool__(self):
        return self._us() != 0
    def __str__(self):
        mm, ss = divmod(self.seconds, 60)
        hh, mm = divmod(mm, 60)
        s = str(hh) + ":" + _p2(mm) + ":" + _p2(ss)
        if self.days:
            s = str(self.days) + (" days, " if abs(self.days) != 1 else " day, ") + s
        if self.microseconds:
            s += "." + _pad(self.microseconds, 6)
        return s
    def __repr__(self):
        parts = []
        if self.days:
            parts.append("days=" + str(self.days))
        if self.seconds:
            parts.append("seconds=" + str(self.seconds))
        if self.microseconds:
            parts.append("microseconds=" + str(self.microseconds))
        return "datetime.timedelta(" + (", ".join(parts) if parts else "0") + ")"

timedelta.min = timedelta(-999999999)
timedelta.max = timedelta(days=999999999, hours=23, minutes=59, seconds=59, microseconds=999999)
timedelta.resolution = timedelta(microseconds=1)

def _strftime(fmt, y, m, d, hh, mi, ss, us, wd, yday):
    out = []
    i = 0
    n = len(fmt)
    while i < n:
        c = fmt[i]
        if c != "%" or i + 1 >= n:
            out.append(c)
            i += 1
            continue
        k = fmt[i + 1]
        i += 2
        if k == "Y":
            out.append(_pad(y, 4))
        elif k == "y":
            out.append(_p2(y % 100))
        elif k == "m":
            out.append(_p2(m))
        elif k == "d":
            out.append(_p2(d))
        elif k == "H":
            out.append(_p2(hh))
        elif k == "I":
            out.append(_p2(hh % 12 if hh % 12 else 12))
        elif k == "p":
            out.append("AM" if hh < 12 else "PM")
        elif k == "M":
            out.append(_p2(mi))
        elif k == "S":
            out.append(_p2(ss))
        elif k == "f":
            out.append(_pad(us, 6))
        elif k == "j":
            out.append(_pad(yday, 3))
        elif k == "a":
            out.append(_DAYNAMES[wd][:3])
        elif k == "A":
            out.append(_DAYNAMES[wd])
        elif k == "b" or k == "h":
            out.append(_MONTHNAMES[m][:3])
        elif k == "B":
            out.append(_MONTHNAMES[m])
        elif k == "w":
            out.append(str((wd + 1) % 7))
        elif k == "u":
            out.append(str(wd + 1))
        elif k == "e":
            out.append((" " if d < 10 else "") + str(d))
        elif k == "F":
            out.append(_pad(y, 4) + "-" + _p2(m) + "-" + _p2(d))
        elif k == "T":
            out.append(_p2(hh) + ":" + _p2(mi) + ":" + _p2(ss))
        elif k == "D":
            out.append(_p2(m) + "/" + _p2(d) + "/" + _p2(y % 100))
        elif k == "c":
            out.append(_DAYNAMES[wd][:3] + " " + _MONTHNAMES[m][:3] + " " + (" " if d < 10 else "") + str(d) + " " + _p2(hh) + ":" + _p2(mi) + ":" + _p2(ss) + " " + _pad(y, 4))
        elif k == "x":
            out.append(_p2(m) + "/" + _p2(d) + "/" + _p2(y % 100))
        elif k == "X":
            out.append(_p2(hh) + ":" + _p2(mi) + ":" + _p2(ss))
        elif k == "z" or k == "Z":
            pass
        elif k == "%":
            out.append("%")
        else:
            out.append("%" + k)
    return "".join(out)

class date:
    def __init__(self, year, month, day):
        _check_date(year, month, day)
        self.year = year
        self.month = month
        self.day = day
    @classmethod
    def fromordinal(cls, n):
        y, m, d = _ord2ymd(n)
        return cls(y, m, d)
    @classmethod
    def today(cls):
        return cls.fromtimestamp(_now())
    @classmethod
    def fromtimestamp(cls, t):
        days = int(t // 86400)
        y, m, d = _ord2ymd(days + 719163)
        return cls(y, m, d)
    @classmethod
    def fromisoformat(cls, s):
        if not isinstance(s, str):
            raise TypeError("fromisoformat: argument must be str")
        if len(s) == 10 and s[4] == "-" and s[7] == "-":
            return cls(_int(s[0:4], s), _int(s[5:7], s), _int(s[8:10], s))
        if len(s) == 8 and s.isdigit():
            return cls(int(s[0:4]), int(s[4:6]), int(s[6:8]))
        raise ValueError("Invalid isoformat string: " + repr(s))
    @classmethod
    def fromisocalendar(cls, year, week, day):
        first = _iso_week1_monday(year)
        return cls.fromordinal(first + (week - 1) * 7 + day - 1)
    def toordinal(self):
        return _ymd2ord(self.year, self.month, self.day)
    def weekday(self):
        return (self.toordinal() + 6) % 7
    def isoweekday(self):
        return self.toordinal() % 7 or 7
    def isocalendar(self):
        year = self.year
        week1 = _iso_week1_monday(year)
        today = self.toordinal()
        week, day = divmod(today - week1, 7)
        if week < 0:
            year -= 1
            week1 = _iso_week1_monday(year)
            week, day = divmod(today - week1, 7)
        elif week >= 52:
            if today >= _iso_week1_monday(year + 1):
                year += 1
                week = 0
        return (year, week + 1, day + 1)
    def replace(self, year=None, month=None, day=None):
        return type(self)(self.year if year is None else year, self.month if month is None else month, self.day if day is None else day)
    def timetuple(self):
        return (self.year, self.month, self.day, 0, 0, 0, self.weekday(), self._yday(), -1)
    def _yday(self):
        return self.toordinal() - _ymd2ord(self.year, 1, 1) + 1
    def isoformat(self):
        return _pad(self.year, 4) + "-" + _p2(self.month) + "-" + _p2(self.day)
    def strftime(self, fmt):
        return _strftime(fmt, self.year, self.month, self.day, 0, 0, 0, 0, self.weekday(), self._yday())
    def __format__(self, spec):
        return self.strftime(spec) if spec else str(self)
    def ctime(self):
        return self.strftime("%c")
    def __str__(self):
        return self.isoformat()
    def __repr__(self):
        return "datetime.date(" + str(self.year) + ", " + str(self.month) + ", " + str(self.day) + ")"
    def _key(self):
        return self.toordinal()
    def __eq__(self, o):
        return isinstance(o, date) and not isinstance(o, datetime) and self._key() == o._key()
    def __lt__(self, o):
        if not isinstance(o, date) or isinstance(o, datetime):
            raise TypeError("can't compare date to " + _tn(o))
        return self._key() < o._key()
    def __hash__(self):
        return hash(self._key())
    def __add__(self, o):
        if isinstance(o, timedelta):
            n = self.toordinal() + o.days
            if n < 1 or n > 3652059:
                raise OverflowError("date value out of range")
            return type(self).fromordinal(n)
        return NotImplemented
    def __radd__(self, o):
        return self.__add__(o)
    def __sub__(self, o):
        if isinstance(o, timedelta):
            return self + timedelta(-o.days)
        if isinstance(o, date):
            return timedelta(self.toordinal() - o.toordinal())
        return NotImplemented

date.min = date(1, 1, 1)
date.max = date(9999, 12, 31)
date.resolution = timedelta(1)

def _iso_week1_monday(year):
    first = _ymd2ord(year, 1, 1)
    wd = (first + 6) % 7
    monday = first - wd
    if wd > 3:
        monday += 7
    return monday

def _int(t, s):
    if not t.isdigit():
)VX"
R"VX(        raise ValueError("Invalid isoformat string: " + repr(s))
    return int(t)

class time:
    def __init__(self, hour=0, minute=0, second=0, microsecond=0):
        _check_time(hour, minute, second, microsecond)
        self.hour = hour
        self.minute = minute
        self.second = second
        self.microsecond = microsecond
        self.tzinfo = None
    @classmethod
    def fromisoformat(cls, s):
        h, mi, sec, us = _parse_time(s, s)
        return cls(h, mi, sec, us)
    def replace(self, hour=None, minute=None, second=None, microsecond=None):
        return time(self.hour if hour is None else hour, self.minute if minute is None else minute, self.second if second is None else second, self.microsecond if microsecond is None else microsecond)
    def isoformat(self, timespec="auto"):
        return _fmt_time(self.hour, self.minute, self.second, self.microsecond, timespec)
    def strftime(self, fmt):
        return _strftime(fmt, 1900, 1, 1, self.hour, self.minute, self.second, self.microsecond, 0, 1)
    def __format__(self, spec):
        return self.strftime(spec) if spec else str(self)
    def __str__(self):
        return self.isoformat()
    def __repr__(self):
        args = [self.hour, self.minute]
        if self.second or self.microsecond:
            args.append(self.second)
        if self.microsecond:
            args.append(self.microsecond)
        return "datetime.time(" + ", ".join([str(a) for a in args]) + ")"
    def _key(self):
        return ((self.hour * 60 + self.minute) * 60 + self.second) * 1000000 + self.microsecond
    def __eq__(self, o):
        return isinstance(o, time) and self._key() == o._key()
    def __lt__(self, o):
        if not isinstance(o, time):
            raise TypeError("can't compare time to " + _tn(o))
        return self._key() < o._key()
    def __hash__(self):
        return hash(self._key())
    def __bool__(self):
        return True

time.min = time(0, 0, 0)
time.max = time(23, 59, 59, 999999)
time.resolution = timedelta(microseconds=1)

def _fmt_time(h, m, s, us, timespec):
    if timespec == "auto":
        timespec = "microseconds" if us else "seconds"
    if timespec == "hours":
        return _p2(h)
    if timespec == "minutes":
        return _p2(h) + ":" + _p2(m)
    base = _p2(h) + ":" + _p2(m) + ":" + _p2(s)
    if timespec == "seconds":
        return base
    if timespec == "milliseconds":
        return base + "." + _pad(us // 1000, 3)
    if timespec == "microseconds":
        return base + "." + _pad(us, 6)
    raise ValueError("Unknown timespec value")

def _parse_time(t, s):
    if len(t) < 2 or not t[0:2].isdigit():
        raise ValueError("Invalid isoformat string: " + repr(s))
    h = int(t[0:2])
    mi = 0
    sec = 0
    us = 0
    rest = t[2:]
    if rest:
        if rest[0] == ":":
            rest = rest[1:]
        mi = _int(rest[0:2], s)
        rest = rest[2:]
    if rest:
        if rest[0] == ":":
            rest = rest[1:]
        sec = _int(rest[0:2], s)
        rest = rest[2:]
    if rest:
        if rest[0] != "." and rest[0] != ",":
            raise ValueError("Invalid isoformat string: " + repr(s))
        frac = rest[1:]
        if not frac.isdigit() or len(frac) == 0:
            raise ValueError("Invalid isoformat string: " + repr(s))
        frac = (frac + "000000")[:6]
        us = int(frac)
    return h, mi, sec, us

class datetime(date):
    def __init__(self, year, month, day, hour=0, minute=0, second=0, microsecond=0):
        _check_date(year, month, day)
        _check_time(hour, minute, second, microsecond)
        self.year = year
        self.month = month
        self.day = day
        self.hour = hour
        self.minute = minute
        self.second = second
        self.microsecond = microsecond
        self.tzinfo = None
    @classmethod
    def combine(cls, d, t):
        return cls(d.year, d.month, d.day, t.hour, t.minute, t.second, t.microsecond)
    @classmethod
    def fromtimestamp(cls, t):
        us = round(t * 1000000)
        days, rest = divmod(us, 86400000000)
        y, m, d = _ord2ymd(int(days) + 719163)
        s, us = divmod(rest, 1000000)
        mi, s = divmod(s, 60)
        h, mi = divmod(mi, 60)
        return cls(y, m, d, int(h), int(mi), int(s), int(us))
    @classmethod
    def utcfromtimestamp(cls, t):
        return cls.fromtimestamp(t)
    @classmethod
    def now(cls):
        return cls.fromtimestamp(_now())
    @classmethod
    def utcnow(cls):
        return cls.fromtimestamp(_now())
    @classmethod
    def today(cls):
        return cls.fromtimestamp(_now())
    @classmethod
    def fromordinal(cls, n):
        y, m, d = _ord2ymd(n)
        return cls(y, m, d)
    @classmethod
    def fromisoformat(cls, s):
        if not isinstance(s, str):
            raise TypeError("fromisoformat: argument must be str")
        dpart = s[:10]
        d = date.fromisoformat(dpart)
        if len(s) == 10:
            return cls(d.year, d.month, d.day)
        if s[10] != "T" and s[10] != " ":
            raise ValueError("Invalid isoformat string: " + repr(s))
        h, mi, sec, us = _parse_time(s[11:], s)
        return cls(d.year, d.month, d.day, h, mi, sec, us)
    @classmethod
    def strptime(cls, text, fmt):
        vals = {"Y": 1900, "m": 1, "d": 1, "H": 0, "M": 0, "S": 0, "f": 0}
        pm = None
        i = 0
        j = 0
        while i < len(fmt):
            c = fmt[i]
            if c == "%" and i + 1 < len(fmt):
                k = fmt[i + 1]
                i += 2
                if k == "%":
                    if j >= len(text) or text[j] != "%":
                        raise ValueError("time data " + repr(text) + " does not match format " + repr(fmt))
                    j += 1
                    continue
                if k in ("b", "B"):
                    found = False
                    for mn in range(1, 13):
                        name = _MONTHNAMES[mn] if k == "B" else _MONTHNAMES[mn][:3]
                        if text[j:j + len(name)].lower() == name.lower():
                            vals["m"] = mn
                            j += len(name)
                            found = True
                            break
                    if not found:
                        raise ValueError("time data " + repr(text) + " does not match format " + repr(fmt))
                    continue
                if k == "p":
                    t2 = text[j:j + 2].upper()
                    if t2 != "AM" and t2 != "PM":
                        raise ValueError("time data " + repr(text) + " does not match format " + repr(fmt))
                    pm = t2 == "PM"
                    j += 2
                    continue
                width = {"Y": 4, "y": 2, "m": 2, "d": 2, "H": 2, "I": 2, "M": 2, "S": 2, "f": 6, "j": 3}
                if k not in width:
                    raise ValueError("'" + k + "' is a bad directive in format " + repr(fmt))
                st = j
                while j < len(text) and j - st < width[k] and text[j].isdigit():
                    j += 1
                if j == st:
                    raise ValueError("time data " + repr(text) + " does not match format " + repr(fmt))
                num = text[st:j]
                if k == "y":
                    v = int(num)
                    vals["Y"] = 2000 + v if v < 69 else 1900 + v
                elif k == "I":
                    vals["H"] = int(num)
                elif k == "f":
                    vals["f"] = int((num + "000000")[:6])
                elif k == "j":
                    vals["j"] = int(num)
                else:
                    vals[k] = int(num)
            else:
                if j >= len(text) or text[j] != c:
                    raise ValueError("time data " + repr(text) + " does not match format " + repr(fmt))
                i += 1
                j += 1
        if j != len(text):
            raise ValueError("unconverted data remains: " + text[j:])
        h = vals["H"]
        if pm is not None:
            h = h % 12 + (12 if pm else 0)
        if "j" in vals:
            dd = date.fromordinal(_ymd2ord(vals["Y"], 1, 1) + vals["j"] - 1)
            return cls(dd.year, dd.month, dd.day, h, vals["M"], vals["S"], vals["f"])
        return cls(vals["Y"], vals["m"], vals["d"], h, vals["M"], vals["S"], vals["f"])
    def date(self):
        return date(self.year, self.month, self.day)
    def time(self):
        return time(self.hour, self.minute, self.second, self.microsecond)
    def replace(self, year=None, month=None, day=None, hour=None, minute=None, second=None, microsecond=None):
        return datetime(self.year if year is None else year, self.month if month is None else month, self.day if day is None else day,
                        self.hour if hour is None else hour, self.minute if minute is None else minute,
                        self.second if second is None else second, self.microsecond if microsecond is None else microsecond)
    def timestamp(self):
        return (self._us() - 719163 * 86400000000) / 1000000
    def timetuple(self):
        return (self.year, self.month, self.day, self.hour, self.minute, self.second, self.weekday(), self._yday(), -1)
    def _us(self):
        return ((self.toordinal() * 86400 + self.hour * 3600 + self.minute * 60 + self.second) * 1000000) + self.microsecond
    def isoformat(self, sep="T", timespec="auto"):
        return date.isoformat(self) + sep + _fmt_time(self.hour, self.minute, self.second, self.microsecond, timespec)
    def strftime(self, fmt):
        return _strftime(fmt, self.year, self.month, self.day, self.hour, self.minute, self.second, self.microsecond, self.weekday(), self._yday())
    def __str__(self):
        return self.isoformat(" ")
    def __repr__(self):
        args = [self.year, self.month, self.day, self.hour, self.minute]
        if self.second or self.microsecond:
            args.append(self.second)
        if self.microsecond:
            args.append(self.microsecond)
        return "datetime.datetime(" + ", ".join([str(a) for a in args]) + ")"
    def _key(self):
        return self._us()
    def __eq__(self, o):
        return isinstance(o, datetime) and self._us() == o._us()
    def __lt__(self, o):
        if not isinstance(o, datetime):
            raise TypeError("can't compare datetime.datetime to " + _tn(o))
        return self._us() < o._us()
    def __hash__(self):
        return hash(self._us())
    def __add__(self, o):
        if isinstance(o, timedelta):
            us = self._us() + o._us()
            days, rest = divmod(us, 86400000000)
            if days < 1 or days > 3652059:
                raise OverflowError("date value out of range")
            y, m, d = _ord2ymd(days)
            s, micro = divmod(rest, 1000000)
            mi, s = divmod(s, 60)
            h, mi = divmod(mi, 60)
            return datetime(y, m, d, h, mi, s, micro)
        return NotImplemented
    def __radd__(self, o):
        return self.__add__(o)
    def __sub__(self, o):
        if isinstance(o, timedelta):
            return self + (-o)
        if isinstance(o, datetime):
            return timedelta(microseconds=self._us() - o._us())
        return NotImplemented

datetime.min = datetime(1, 1, 1)
datetime.max = datetime(9999, 12, 31, 23, 59, 59, 999999)
datetime.resolution = timedelta(microseconds=1)

def _now():
    import time as _t
    return _t.time()

)VX";

const char* SYS = R"VX(
maxsize = 9223372036854775807
byteorder = "little"
version_info = (1, 0, 0, "final", 0)
version = "1.0.0 (Vexa VX, C++20 bytecode VM)"
platform = __sys_platform()
argv = __sys_argv()
path = __sys_path()

class _Implementation:
    name = "vexa"
    version = version_info
    cache_tag = None

implementation = _Implementation()

class _Stream:
    def __init__(self, err):
        self._err = err
    def write(self, s):
        s = str(s)
        __sys_write(s, self._err)
        return len(s)
    def flush(self):
        __sys_flush(self._err)
    def isatty(self):
        return False

stdout = _Stream(False)
stderr = _Stream(True)

def exit(code=None):
    raise SystemExit(code)

def getrecursionlimit():
    return __sys_getrec()

def setrecursionlimit(n):
    __sys_setrec(n)
)VX";

struct Src { const char* name; const char* src; };
const Src MODULES[] = {{"collections", COLLECTIONS}, {"statistics", STATISTICS}, {"re", RE}, {"datetime", DATETIME}, {"sys", SYS}};

}  // namespace

// Returns true and installs the module if `name` is one of the VX-written standard modules.
void VM::emitText(const std::string& text, bool err, bool flush) {
    std::string& pend = err ? errPending : printPending;
    auto& out = err && printErr ? printErr : print;
    std::string all = pend + text;
    pend.clear();
    size_t st = 0;
    for (size_t nl; (nl = all.find('\n', st)) != std::string::npos; st = nl + 1) out(all.substr(st, nl - st));
    pend = all.substr(st);
    if (pend.size() > limits.maxString) pend.clear();
    if (flush && !pend.empty()) { out(pend); pend.clear(); }
}

void VM::installSysNatives() {
    if (hostMaxDepth == 0) hostMaxDepth = limits.maxDepth;
    defineNative("__sys_platform", [](VM& vm, int, Value*, const KwArgs*) {
#if defined(__ANDROID__)
        return vm.strv("android");
#elif defined(_WIN32)
        return vm.strv("win32");
#elif defined(__APPLE__)
        return vm.strv("darwin");
#else
        return vm.strv("linux");
#endif
    });
    auto strList = [](VM& vm, const std::vector<std::string>& v) {
        ObjList* l = vm.list();
        vm.roots.push_back(Value::obj(l));
        for (auto& s : v) l->v.push_back(vm.strv(s));
        vm.roots.pop_back();
        return Value::obj(l);
    };
    defineNative("__sys_argv", [strList](VM& vm, int, Value*, const KwArgs*) { return strList(vm, vm.sysArgv.empty() ? std::vector<std::string>{""} : vm.sysArgv); });
    defineNative("__sys_path", [strList](VM& vm, int, Value*, const KwArgs*) { return strList(vm, vm.sysPath); });
    defineNative("__sys_write", [](VM& vm, int argc, Value* a, const KwArgs*) {
        if (argc != 2) vm.fail("TypeError", "write() takes 1 argument");
        vm.emitText(vm.toStr(a[0]), vm.truthy(a[1]));
        return Value::nil();
    });
    defineNative("__sys_flush", [](VM& vm, int, Value* a, const KwArgs*) { vm.emitText("", vm.truthy(a[0]), true); return Value::nil(); });
    defineNative("__sys_getrec", [](VM& vm, int, Value*, const KwArgs*) { return Value::num(vm.limits.maxDepth); });
    defineNative("__sys_setrec", [](VM& vm, int, Value* a, const KwArgs*) {
        int64_t n = vm.intArg(a[0], "setrecursionlimit");
        if (n < 1) vm.fail("ValueError", "recursion limit must be greater or equal than 1");
        // the host's limit is a sandbox guarantee: programs may lower it, never raise it above the host's value
        vm.limits.maxDepth = (int)std::min<int64_t>(n, vm.hostMaxDepth);
        return Value::nil();
    });
}

bool VM::installVxModule(const std::string& name) {
    for (auto& m : MODULES) {
        if (name != m.name) continue;
        if (name == "re") installRegexNatives();
        if (name == "sys") installSysNatives();
        ObjDict* mod = module(name);
        ObjDict* saved = compilingGlobals;
        compilingGlobals = mod;
        ObjFunc* fn;
        try { fn = compile(*this, m.src, name); } catch (...) { compilingGlobals = saved; throw; }
        compilingGlobals = saved;
        roots.push_back(Value::obj(fn));
        ObjClosure* cl = alloc<ObjClosure>(fn);
        roots.back() = Value::obj(cl);
        try { callValue(Value::obj(cl), 0, nullptr); } catch (...) { roots.pop_back(); throw; }
        roots.pop_back();
        return true;
    }
    return false;
}

}  // namespace vx
