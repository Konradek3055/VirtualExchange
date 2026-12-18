// VX standard library: json (every profile), fs / os / socket (standard profile only).
//
// The host decides the profile. Games and AI-generated code run in the sandbox and get only `json`.
// The `vx` command-line program calls installStandard(), which adds file, OS and network access.
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

#include "vx.h"

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#pragma comment(lib, "ws2_32.lib")
using sock_t = SOCKET;
static const sock_t BAD_SOCK = INVALID_SOCKET;
static void closeSock(sock_t s) { closesocket(s); }
#else
#include <netdb.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
using sock_t = int;
static const sock_t BAD_SOCK = -1;
static void closeSock(sock_t s) { close(s); }
#endif

namespace vx {

ObjFunc* compile(VM& vm, const std::string& src, const std::string& name);

namespace fs = std::filesystem;

namespace {

ObjNative* native(VM& vm, const char* name, NativeFn fn) { return vm.alloc<ObjNative>(name, std::move(fn)); }

void put(VM& vm, ObjDict* m, const char* name, NativeFn fn) {
    Value f = Value::obj(native(vm, name, std::move(fn)));
    vm.roots.push_back(f);
    m->set(vm.strv(name), f);
    vm.roots.pop_back();
}

void needArgs(VM& vm, const char* fn, int argc, int lo, int hi) {
    if (argc < lo || argc > hi) vm.fail("TypeError", std::string(fn) + "() takes " + std::to_string(lo) + (lo == hi ? "" : "–" + std::to_string(hi)) + " arguments, got " + std::to_string(argc));
}

const std::string& strArg(VM& vm, Value v, const char* fn) {
    if (!v.isObj() || v.o->type != OT::Str) vm.fail("TypeError", std::string(fn) + ": expected a str, got " + vm.typeName(v));
    return ((ObjStr*)v.o)->s;
}

// ---------------------------------------------------------------- json
struct JsonParser {
    VM& vm;
    const std::string& s;
    size_t i = 0;
    int depth = 0;
    [[noreturn]] void bad(const std::string& m) { vm.fail("ValueError", "json: " + m + " at position " + std::to_string(i)); }
    void ws() { while (i < s.size() && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++; }
    bool lit(const char* w) { size_t n = std::strlen(w); if (s.compare(i, n, w) == 0) { i += n; return true; } return false; }
    static void utf8(std::string& out, uint32_t c) {
        if (c < 0x80) out += (char)c;
        else if (c < 0x800) { out += (char)(0xC0 | (c >> 6)); out += (char)(0x80 | (c & 63)); }
        else if (c < 0x10000) { out += (char)(0xE0 | (c >> 12)); out += (char)(0x80 | ((c >> 6) & 63)); out += (char)(0x80 | (c & 63)); }
        else { out += (char)(0xF0 | (c >> 18)); out += (char)(0x80 | ((c >> 12) & 63)); out += (char)(0x80 | ((c >> 6) & 63)); out += (char)(0x80 | (c & 63)); }
    }
    uint32_t hex4() {
        if (i + 4 > s.size()) bad("bad \\u escape");
        uint32_t c = 0;
        for (int k = 0; k < 4; k++) {
            char h = s[i++];
            c = c * 16 + (h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10 : h >= 'A' && h <= 'F' ? h - 'A' + 10 : (bad("bad \\u escape"), 0));
        }
        return c;
    }
    std::string str() {
        i++;   // "
        std::string out;
        while (true) {
            if (i >= s.size()) bad("unterminated string");
            char c = s[i++];
            if (c == '"') break;
            if (c != '\\') { out += c; continue; }
            if (i >= s.size()) bad("unterminated string");
            char e = s[i++];
            switch (e) {
                case '"': out += '"'; break; case '\\': out += '\\'; break; case '/': out += '/'; break;
                case 'b': out += '\b'; break; case 'f': out += '\f'; break; case 'n': out += '\n'; break;
                case 'r': out += '\r'; break; case 't': out += '\t'; break;
                case 'u': {
                    uint32_t c1 = hex4();
                    if (c1 >= 0xD800 && c1 < 0xDC00 && i + 6 <= s.size() && s[i] == '\\' && s[i + 1] == 'u') {
                        i += 2;
                        uint32_t c2 = hex4();
                        c1 = 0x10000 + ((c1 - 0xD800) << 10) + (c2 - 0xDC00);
                    }
                    utf8(out, c1);
                    break;
                }
                default: bad("bad escape");
            }
            if (out.size() > vm.limits.maxString) vm.error("json: string too long");
        }
        return out;
    }
    Value value() {
        ws();
        if (i >= s.size()) bad("unexpected end");
        if (++depth > 200) bad("nested too deeply");
        struct D { int& d; ~D() { d--; } } dg{depth};
        char c = s[i];
        if (c == '{') {
            i++;
            ObjDict* d = vm.dict();
            Value dv = Value::obj(d);
            vm.roots.push_back(dv);
            ws();
            if (i < s.size() && s[i] == '}') { i++; vm.roots.pop_back(); return dv; }
            while (true) {
                ws();
                if (i >= s.size() || s[i] != '"') bad("expected a key");
                Value k = vm.strv(str());
                vm.roots.push_back(k);
                ws();
                if (i >= s.size() || s[i] != ':') bad("expected ':'");
                i++;
                Value v = value();
                if (d->keys.size() >= vm.limits.maxCollection) vm.error("json: object too large");
                d->set(k, v);
                vm.roots.pop_back();
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == '}') { i++; break; }
                bad("expected ',' or '}'");
            }
            vm.roots.pop_back();
            return dv;
        }
        if (c == '[') {
            i++;
            ObjList* l = vm.list();
            Value lv = Value::obj(l);
            vm.roots.push_back(lv);
            ws();
            if (i < s.size() && s[i] == ']') { i++; vm.roots.pop_back(); return lv; }
            while (true) {
                l->v.push_back(value());
                if (l->v.size() > vm.limits.maxCollection) vm.error("json: array too large");
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == ']') { i++; break; }
                bad("expected ',' or ']'");
            }
            vm.roots.pop_back();
            return lv;
        }
        if (c == '"') return vm.strv(str());
        if (lit("true")) return Value::boolean(true);
        if (lit("false")) return Value::boolean(false);
        if (lit("null")) return Value::nil();
        size_t st = i;
        if (s[i] == '-') i++;
        while (i < s.size() && std::isdigit((unsigned char)s[i])) i++;
        bool fl = false;
        if (i < s.size() && s[i] == '.') { fl = true; i++; while (i < s.size() && std::isdigit((unsigned char)s[i])) i++; }
        if (i < s.size() && (s[i] == 'e' || s[i] == 'E')) { fl = true; i++; if (i < s.size() && (s[i] == '+' || s[i] == '-')) i++; while (i < s.size() && std::isdigit((unsigned char)s[i])) i++; }
        if (i == st || (i == st + 1 && s[st] == '-')) bad("unexpected character");
        return Value::numf(std::strtod(s.c_str() + st, nullptr), fl);
    }
};

void jsonEscape(std::string& out, const std::string& s) {
    out += '"';
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break; case '\\': out += "\\\\"; break; case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break; case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) { char b[8]; snprintf(b, sizeof b, "\\u%04x", c); out += b; }
                else out += (char)c;
        }
    }
    out += '"';
}

void jsonDump(VM& vm, Value v, std::string& out, int indent, int level) {
    if (level > 200) vm.fail("ValueError", "json.dumps: nested too deeply (circular reference?)");
    if (out.size() > vm.limits.maxString) vm.error("json.dumps: result too long");
    auto nl = [&](int lv) { if (indent > 0) { out += '\n'; out.append((size_t)(indent * lv), ' '); } };
    if (v.isNil()) { out += "null"; return; }
    if (v.isBool()) { out += v.b ? "true" : "false"; return; }
    if (v.isNum()) {
        if (!std::isfinite(v.n)) vm.fail("ValueError", "json.dumps: NaN and infinity are not valid JSON");
        out += vm.toStr(v);
        return;
    }
    if (v.isObj()) {
        switch (v.o->type) {
            case OT::Str: jsonEscape(out, ((ObjStr*)v.o)->s); return;
            case OT::List: {
                auto& l = ((ObjList*)v.o)->v;
                out += '[';
                for (size_t i = 0; i < l.size(); i++) { if (i) out += indent > 0 ? "," : ", "; nl(level + 1); jsonDump(vm, l[i], out, indent, level + 1); }
                if (!l.empty()) nl(level);
                out += ']';
                return;
            }
            case OT::Dict: {
                auto* d = (ObjDict*)v.o;
                if (d->isSet) break;
                out += '{';
                for (size_t i = 0; i < d->keys.size(); i++) {
                    if (i) out += indent > 0 ? "," : ", ";
                    nl(level + 1);
                    Value k = d->keys[i];
                    if (k.isObj() && k.o->type == OT::Str) jsonEscape(out, ((ObjStr*)k.o)->s);
                    else if (k.isNum() || k.isBool() || k.isNil()) jsonEscape(out, k.isNil() ? "null" : vm.toStr(k));
                    else vm.fail("TypeError", "json.dumps: keys must be str, int, float, bool or None");
                    out += ": ";
                    jsonDump(vm, d->vals[i], out, indent, level + 1);
                }
                if (!d->keys.empty()) nl(level);
                out += '}';
                return;
            }
            case OT::Vec: { auto* w = (ObjVec*)v.o; out += "[" + vm.toStr(Value::fnum(w->x)) + ", " + vm.toStr(Value::fnum(w->y)) + ", " + vm.toStr(Value::fnum(w->z)) + "]"; return; }
            default: break;
        }
    }
    vm.fail("TypeError", std::string("json.dumps: object of type ") + vm.typeName(v) + " is not JSON serializable");
}

// ---------------------------------------------------------------- fs / os
[[noreturn]] void osError(VM& vm, const std::string& what, const std::string& path, const std::error_code& ec) {
    bool missing = ec == std::errc::no_such_file_or_directory;
    vm.fail(missing ? "FileNotFoundError" : "OSError", what + " '" + path + "': " + ec.message());
}

std::string readAll(VM& vm, const std::string& path) {
    std::error_code ec;
    if (!fs::exists(path, ec)) osError(vm, "Cannot open", path, std::make_error_code(std::errc::no_such_file_or_directory));
    auto size = fs::file_size(path, ec);
    if (ec) osError(vm, "Cannot read", path, ec);
    if (size > vm.limits.maxString) vm.fail("OSError", "File too large for a string: '" + path + "'");
    std::ifstream f(path, std::ios::binary);
    if (!f) osError(vm, "Cannot open", path, std::make_error_code(std::errc::permission_denied));
    std::stringstream ss;
    ss << f.rdbuf();
    return ss.str();
}

void writeAll(VM& vm, const std::string& path, const std::string& data, bool append) {
    std::ofstream f(path, std::ios::binary | (append ? std::ios::app : std::ios::trunc));
    if (!f) osError(vm, "Cannot write", path, std::make_error_code(std::errc::permission_denied));
    f.write(data.data(), (std::streamsize)data.size());
    if (!f) osError(vm, "Cannot write", path, std::make_error_code(std::errc::io_error));
}

// ---------------------------------------------------------------- socket (blocking TCP)
struct NetInit {
    NetInit() {
#ifdef _WIN32
        WSADATA w;
        WSAStartup(MAKEWORD(2, 2), &w);
#endif
    }
};

[[noreturn]] void netError(VM& vm, const std::string& what) {
#ifdef _WIN32
    int code = WSAGetLastError();
#else
    int code = errno;
#endif
    vm.fail("OSError", what + " (error " + std::to_string(code) + ")");
}

sock_t checkSock(VM& vm, Value v, const char* fn) {
    int64_t s = vm.intArg(v, fn);
    for (auto x : vm.openSockets) if (x == s) return (sock_t)s;
    vm.fail("OSError", std::string(fn) + ": not a socket opened by this program");
}

Value newSock(VM& vm, sock_t s) {
    vm.openSockets.push_back((int64_t)s);
    return Value::num((double)(int64_t)s);
}

const char* HTTP_SRC = R"VX(
CRLF = "\r\n"

def _split_url(url):
    if not url.startswith("http://"):
        raise ValueError("http: only http:// URLs are supported (https needs TLS, planned)")
    rest = url[7:]
    slash = rest.find("/")
    hostport = rest if slash < 0 else rest[:slash]
    path = "/" if slash < 0 else rest[slash:]
    host = hostport
    port = 80
    if ":" in hostport:
        host = hostport[:hostport.find(":")]
        port = int(hostport[hostport.find(":") + 1:])
    return host, port, path

def request(method, url, body="", headers=None):
    host, port, path = _split_url(url)
    s = socket.connect(host, port)
    try:
        h = {"Host": host, "Connection": "close", "User-Agent": "vx"}
        if headers:
            h.update(headers)
        if body:
            h["Content-Length"] = str(len(body))
        head = method + " " + path + " HTTP/1.0" + CRLF
        for k, v in h.items():
            head += k + ": " + v + CRLF
        socket.send(s, head + CRLF + body)
        data = ""
        while True:
            part = socket.recv(s)
            if part == "":
                break
            data += part
    finally:
        socket.close(s)
    sep = data.find(CRLF + CRLF)
    if sep < 0:
        raise OSError("http: bad response")
    lines = data[:sep].split(CRLF)
    status = int(lines[0].split(" ")[1])
    hdrs = {}
    for line in lines[1:]:
        i = line.find(":")
        if i > 0:
            hdrs[line[:i].strip().lower()] = line[i + 1:].strip()
    return {"status": status, "headers": hdrs, "body": data[sep + 4:]}

def get(url, headers=None):
    return request("GET", url, "", headers)

def post(url, body, headers=None):
    return request("POST", url, body, headers)
)VX";

}  // namespace

// json: pure computation, available in every profile (also in games)
void VM::installJson() {
    ObjDict* m = module("json");
    put(*this, m, "loads", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "loads", argc, 1, 1);
        const std::string& s = strArg(vm, a[0], "json.loads");
        JsonParser p{vm, s};
        Value v = p.value();
        p.ws();
        if (p.i != s.size()) p.bad("extra data");
        return v;
    });
    put(*this, m, "dumps", [](VM& vm, int argc, Value* a, const KwArgs* kw) {
        needArgs(vm, "dumps", argc, 1, 1);
        int indent = 0;
        if (kw) for (auto& [k, v] : *kw) {
            if (k->s == "indent") indent = v.isNil() ? 0 : (int)std::max<int64_t>(0, std::min<int64_t>(16, vm.intArg(v, "indent")));
            else vm.fail("TypeError", "dumps() got an unexpected keyword argument '" + k->s + "'");
        }
        std::string out;
        jsonDump(vm, a[0], out, indent, 0);
        return vm.strv(out);
    });
}

// fs, os, socket: only for the `standard` profile (the vx command-line program). Never in games.
void VM::installStandard(const std::vector<std::string>& args) {
    // ---- fs
    ObjDict* f = module("fs");
    put(*this, f, "read_text", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "read_text", argc, 1, 1); return vm.strv(readAll(vm, strArg(vm, a[0], "fs.read_text"))); });
    put(*this, f, "write_text", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "write_text", argc, 2, 2);
        writeAll(vm, strArg(vm, a[0], "fs.write_text"), strArg(vm, a[1], "fs.write_text"), false);
        return Value::nil();
    });
    put(*this, f, "read_bytes", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "read_bytes", argc, 1, 1); return vm.bytes(readAll(vm, strArg(vm, a[0], "fs.read_bytes"))); });
    put(*this, f, "write_bytes", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "write_bytes", argc, 2, 2);
        if (!a[1].isObj() || a[1].o->type != OT::Bytes) vm.fail("TypeError", "fs.write_bytes: expected bytes");
        writeAll(vm, strArg(vm, a[0], "fs.write_bytes"), ((ObjBytes*)a[1].o)->data, false);
        return Value::nil();
    });
    put(*this, f, "append_text", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "append_text", argc, 2, 2);
        writeAll(vm, strArg(vm, a[0], "fs.append_text"), strArg(vm, a[1], "fs.append_text"), true);
        return Value::nil();
    });
    put(*this, f, "exists", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "exists", argc, 1, 1); std::error_code ec; return Value::boolean(fs::exists(strArg(vm, a[0], "fs.exists"), ec)); });
    put(*this, f, "is_file", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "is_file", argc, 1, 1); std::error_code ec; return Value::boolean(fs::is_regular_file(strArg(vm, a[0], "fs.is_file"), ec)); });
    put(*this, f, "is_dir", [](VM& vm, int argc, Value* a, const KwArgs*) { needArgs(vm, "is_dir", argc, 1, 1); std::error_code ec; return Value::boolean(fs::is_directory(strArg(vm, a[0], "fs.is_dir"), ec)); });
    put(*this, f, "size", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "size", argc, 1, 1);
        const std::string& p = strArg(vm, a[0], "fs.size");
        std::error_code ec;
        auto n = fs::file_size(p, ec);
        if (ec) osError(vm, "Cannot stat", p, ec);
        return Value::num((double)n);
    });
    put(*this, f, "list_dir", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "list_dir", argc, 0, 1);
        std::string p = argc ? strArg(vm, a[0], "fs.list_dir") : ".";
        std::error_code ec;
        fs::directory_iterator it(p, ec);
        if (ec) osError(vm, "Cannot list", p, ec);
        std::vector<std::string> names;
        for (auto& e : it) { names.push_back(e.path().filename().string()); if (names.size() > vm.limits.maxCollection) vm.error("fs.list_dir: too many entries"); }
        std::sort(names.begin(), names.end());
        ObjList* l = vm.list();
        vm.roots.push_back(Value::obj(l));
        for (auto& n : names) l->v.push_back(vm.strv(n));
        vm.roots.pop_back();
        return Value::obj(l);
    });
    put(*this, f, "mkdir", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "mkdir", argc, 1, 1);
        const std::string& p = strArg(vm, a[0], "fs.mkdir");
        std::error_code ec;
        fs::create_directories(p, ec);
        if (ec) osError(vm, "Cannot create directory", p, ec);
        return Value::nil();
    });
    put(*this, f, "remove", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "remove", argc, 1, 1);
        const std::string& p = strArg(vm, a[0], "fs.remove");
        std::error_code ec;
        if (fs::is_directory(p, ec)) vm.fail("OSError", "fs.remove removes files only; '" + p + "' is a directory");   // no recursive delete by accident
        if (!fs::remove(p, ec)) osError(vm, "Cannot remove", p, ec ? ec : std::make_error_code(std::errc::no_such_file_or_directory));
        return Value::nil();
    });
    put(*this, f, "rename", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "rename", argc, 2, 2);
        const std::string& p = strArg(vm, a[0], "fs.rename");
        std::error_code ec;
        fs::rename(p, strArg(vm, a[1], "fs.rename"), ec);
        if (ec) osError(vm, "Cannot rename", p, ec);
        return Value::nil();
    });

    // ---- os
    ObjDict* o = module("os");
    ObjList* argl = list();
    roots.push_back(Value::obj(argl));
    for (auto& s : args) argl->v.push_back(strv(s));
    o->set(strv("args"), Value::obj(argl));
    roots.pop_back();
#if defined(__ANDROID__)
    const char* plat = "android";
#elif defined(_WIN32)
    const char* plat = "windows";
#elif defined(__APPLE__)
    const char* plat = "macos";
#else
    const char* plat = "linux";
#endif
    o->set(strv("platform"), strv(plat));
#if defined(__aarch64__) || defined(_M_ARM64)
    o->set(strv("arch"), strv("arm64"));
#elif defined(__x86_64__) || defined(_M_X64)
    o->set(strv("arch"), strv("x64"));
#else
    o->set(strv("arch"), strv("other"));
#endif
    put(*this, o, "env", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "env", argc, 1, 2);
        const char* v = std::getenv(strArg(vm, a[0], "os.env").c_str());
        if (v) return vm.strv(v);
        return argc > 1 ? a[1] : Value::nil();
    });
    put(*this, o, "cwd", [](VM& vm, int argc, Value*, const KwArgs*) { needArgs(vm, "cwd", argc, 0, 0); std::error_code ec; return vm.strv(fs::current_path(ec).string()); });

    // ---- socket: blocking TCP client and server
    static NetInit netInit;
    onDestroy.push_back([this] { for (auto s : openSockets) closeSock((sock_t)s); openSockets.clear(); });
    ObjDict* sk = module("socket");
    // a socket is a dict {"fd": number} wrapped by small functions – simple, inspectable, closes on close()
    put(*this, sk, "connect", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "connect", argc, 2, 2);
        std::string host = strArg(vm, a[0], "socket.connect");
        std::string port = std::to_string(vm.intArg(a[1], "socket.connect"));
        addrinfo hints{}, *res = nullptr;
        hints.ai_family = AF_UNSPEC;
        hints.ai_socktype = SOCK_STREAM;
        if (getaddrinfo(host.c_str(), port.c_str(), &hints, &res) != 0 || !res) vm.fail("OSError", "Cannot resolve host '" + host + "'");
        sock_t s = BAD_SOCK;
        for (addrinfo* p = res; p; p = p->ai_next) {
            s = socket(p->ai_family, p->ai_socktype, p->ai_protocol);
            if (s == BAD_SOCK) continue;
            if (connect(s, p->ai_addr, (int)p->ai_addrlen) == 0) break;
            closeSock(s);
            s = BAD_SOCK;
        }
        freeaddrinfo(res);
        if (s == BAD_SOCK) netError(vm, "Cannot connect to " + host + ":" + port);
        return newSock(vm, s);
    });
    put(*this, sk, "listen", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "listen", argc, 1, 2);
        int64_t port = vm.intArg(a[0], "socket.listen");
        std::string host = argc > 1 ? strArg(vm, a[1], "socket.listen") : "127.0.0.1";
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_port = htons((uint16_t)port);
        if (inet_pton(AF_INET, host.c_str(), &addr.sin_addr) != 1) vm.fail("ValueError", "socket.listen: bad IPv4 address '" + host + "'");
        sock_t s = socket(AF_INET, SOCK_STREAM, 0);
        if (s == BAD_SOCK) netError(vm, "Cannot create socket");
        int yes = 1;
        setsockopt(s, SOL_SOCKET, SO_REUSEADDR, (const char*)&yes, sizeof yes);
        if (bind(s, (sockaddr*)&addr, sizeof addr) != 0 || ::listen(s, 16) != 0) { closeSock(s); netError(vm, "Cannot listen on " + host + ":" + std::to_string(port)); }
        return newSock(vm, s);
    });
    put(*this, sk, "accept", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "accept", argc, 1, 1);
        sock_t c = accept(checkSock(vm, a[0], "socket.accept"), nullptr, nullptr);
        if (c == BAD_SOCK) netError(vm, "accept failed");
        return newSock(vm, c);
    });
    put(*this, sk, "send", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "send", argc, 2, 2);
        sock_t s = checkSock(vm, a[0], "socket.send");
        const std::string& d = a[1].isObj() && a[1].o->type == OT::Bytes ? ((ObjBytes*)a[1].o)->data : strArg(vm, a[1], "socket.send");
        size_t off = 0;
        while (off < d.size()) {
            int n = (int)::send(s, d.data() + off, (int)std::min<size_t>(d.size() - off, 1 << 20), 0);
            if (n <= 0) netError(vm, "send failed");
            off += (size_t)n;
        }
        return Value::num((double)d.size());
    });
    put(*this, sk, "recv", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "recv", argc, 1, 2);
        sock_t s = checkSock(vm, a[0], "socket.recv");
        int64_t max = argc > 1 ? vm.intArg(a[1], "socket.recv") : 65536;
        if (max <= 0 || max > (int64_t)(16 << 20)) vm.fail("ValueError", "socket.recv: size must be 1..16 MiB");
        std::string buf((size_t)max, '\0');
        int n = (int)::recv(s, buf.data(), (int)max, 0);
        if (n < 0) netError(vm, "recv failed");
        buf.resize((size_t)n);       // "" = connection closed
        return vm.strv(buf);
    });
    put(*this, sk, "recv_bytes", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "recv_bytes", argc, 1, 2);
        sock_t s = checkSock(vm, a[0], "socket.recv_bytes");
        int64_t max = argc > 1 ? vm.intArg(a[1], "socket.recv_bytes") : 65536;
        if (max <= 0 || max > (int64_t)(16 << 20)) vm.fail("ValueError", "socket.recv_bytes: size must be 1..16 MiB");
        std::string buf((size_t)max, '\0');
        int n = (int)::recv(s, buf.data(), (int)max, 0);
        if (n < 0) netError(vm, "recv failed");
        buf.resize((size_t)n);       // b"" = connection closed
        return vm.bytes(buf);
    });
    put(*this, sk, "close", [](VM& vm, int argc, Value* a, const KwArgs*) {
        needArgs(vm, "close", argc, 1, 1);
        sock_t s = checkSock(vm, a[0], "socket.close");
        closeSock(s);
        vm.openSockets.erase(std::find(vm.openSockets.begin(), vm.openSockets.end(), (int64_t)s));
        return Value::nil();
    });

    // ---- http (written in VX on top of socket): get, post, request → {"status", "headers", "body"}
    ObjDict* http = module("http");
    http->set(strv("socket"), Value::obj(sk));
    ObjDict* saved = compilingGlobals;
    compilingGlobals = http;
    ObjFunc* fn;
    try { fn = compile(*this, HTTP_SRC, "http"); } catch (...) { compilingGlobals = saved; throw; }
    compilingGlobals = saved;
    roots.push_back(Value::obj(fn));
    ObjClosure* cl = alloc<ObjClosure>(fn);
    roots.back() = Value::obj(cl);
    call(Value::obj(cl), {});
    roots.pop_back();
}

}  // namespace vx
