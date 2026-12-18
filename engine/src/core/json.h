// Mały JSON (bez zależności): format projektów VX, API dla AI, ustawienia edytora.
#pragma once

#include <map>
#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace vxe {

class Json {
public:
    enum Type { Null, Bool, Num, Str, Arr, Obj };

    Json() = default;
    Json(std::nullptr_t) {}
    Json(bool b) : t(Bool), b_(b) {}
    Json(int n) : t(Num), n_(n) {}
    Json(long n) : t(Num), n_((double)n) {}
    Json(long long n) : t(Num), n_((double)n) {}
    Json(size_t n) : t(Num), n_((double)n) {}
    Json(double n) : t(Num), n_(n) {}
    Json(float n) : t(Num), n_(n) {}
    Json(const char* s) : t(Str), s_(s) {}
    Json(std::string s) : t(Str), s_(std::move(s)) {}
    static Json array() { Json j; j.t = Arr; return j; }
    static Json object() { Json j; j.t = Obj; return j; }

    Type type() const { return t; }
    bool isNull() const { return t == Null; }
    bool isNum() const { return t == Num; }
    bool isStr() const { return t == Str; }
    bool isArr() const { return t == Arr; }
    bool isObj() const { return t == Obj; }
    bool isBool() const { return t == Bool; }

    double num(double def = 0) const { return t == Num ? n_ : t == Bool ? (b_ ? 1 : 0) : def; }
    bool boolean(bool def = false) const { return t == Bool ? b_ : t == Num ? n_ != 0 : def; }
    const std::string& str() const { static const std::string empty; return t == Str ? s_ : empty; }
    std::string str(const std::string& def) const { return t == Str ? s_ : def; }

    // tablica
    size_t size() const { return t == Arr ? a_.size() : t == Obj ? o_.size() : 0; }
    const Json& operator[](size_t i) const { static const Json nul; return t == Arr && i < a_.size() ? a_[i] : nul; }
    const Json& operator[](int i) const { return (*this)[(size_t)(i < 0 ? 0 : i)]; }
    Json& at(size_t i) { return a_.at(i); }
    void push(Json v) { if (t != Arr) { t = Arr; a_.clear(); } a_.push_back(std::move(v)); }
    std::vector<Json>& items() { return a_; }
    const std::vector<Json>& items() const { return a_; }
    void erase(size_t i) { if (t == Arr && i < a_.size()) a_.erase(a_.begin() + i); }

    // obiekt (kolejność kluczy zachowana)
    bool has(const std::string& k) const { if (t != Obj) return false; for (auto& kv : o_) if (kv.first == k) return true; return false; }
    const Json& get(const std::string& k) const {
        static const Json nul;
        if (t == Obj) for (auto& kv : o_) if (kv.first == k) return kv.second;
        return nul;
    }
    const Json& operator[](const std::string& k) const { return get(k); }
    const Json& operator[](const char* k) const { return get(k); }
    Json& set(const std::string& k, Json v) {
        if (t != Obj) { t = Obj; o_.clear(); }
        for (auto& kv : o_) if (kv.first == k) { kv.second = std::move(v); return kv.second; }
        o_.emplace_back(k, std::move(v));
        return o_.back().second;
    }
    /** Odwołanie do pola (tworzy, jeśli brak). */
    Json& ref(const std::string& k) {
        if (t != Obj) { t = Obj; o_.clear(); }
        for (auto& kv : o_) if (kv.first == k) return kv.second;
        o_.emplace_back(k, Json());
        return o_.back().second;
    }
    void remove(const std::string& k) {
        for (size_t i = 0; i < o_.size(); i++) if (o_[i].first == k) { o_.erase(o_.begin() + i); return; }
    }
    std::vector<std::pair<std::string, Json>>& fields() { return o_; }
    const std::vector<std::pair<std::string, Json>>& fields() const { return o_; }

    std::string dump(int indent = -1) const;
    /** Parsowanie; przy błędzie rzuca std::runtime_error z pozycją. */
    static Json parse(const std::string& text);

private:
    Type t = Null;
    bool b_ = false;
    double n_ = 0;
    std::string s_;
    std::vector<Json> a_;
    std::vector<std::pair<std::string, Json>> o_;
    void dumpTo(std::string& out, int indent, int depth) const;
};

}  // namespace vxe
