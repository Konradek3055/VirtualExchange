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

struct Src { const char* name; const char* src; };
const Src MODULES[] = {{"collections", COLLECTIONS}, {"statistics", STATISTICS}};

}  // namespace

// Returns true and installs the module if `name` is one of the VX-written standard modules.
bool VM::installVxModule(const std::string& name) {
    for (auto& m : MODULES) {
        if (name != m.name) continue;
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
