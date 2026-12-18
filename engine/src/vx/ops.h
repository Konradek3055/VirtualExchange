// Kody operacji VM. Słowo 32-bit: 8 bitów operacji + 24 bity argumentu. Skoki są bezwzględne.
#pragma once
#include <cstdint>

namespace vx {

enum Op : uint8_t {
    OP_CONST, OP_NIL, OP_TRUE, OP_FALSE, OP_POP, OP_DUP, OP_DUP2, OP_SWAP,
    OP_GET_LOCAL, OP_SET_LOCAL, OP_GET_GLOBAL, OP_SET_GLOBAL, OP_GET_UPVAL, OP_SET_UPVAL,
    OP_GET_ATTR, OP_SET_ATTR, OP_GET_INDEX, OP_SET_INDEX, OP_DEL_INDEX, OP_SLICE,
    OP_BIN, OP_NEG, OP_POS, OP_NOT, OP_CMP,
    OP_JUMP, OP_JUMP_IF_FALSE, OP_JUMP_IF_FALSE_KEEP, OP_JUMP_IF_TRUE_KEEP,
    OP_CALL, OP_CALL_KW, OP_INVOKE, OP_RETURN, OP_CLOSURE,
    OP_BUILD_LIST, OP_BUILD_TUPLE, OP_BUILD_DICT, OP_UNPACK,
    OP_GET_ITER, OP_FOR_ITER, OP_BUILD_STRING, OP_FORMAT,
    OP_CLASS, OP_INHERIT, OP_METHOD, OP_GET_SUPER,
    OP_TRY_BEGIN, OP_TRY_END, OP_RAISE, OP_IMPORT, OP_IMPORT_STAR, OP_LIST_APPEND, OP_DICT_SET, OP_SET_SLICE,
    OP_BNOT, OP_EXC_MATCH, OP_CALL_EX, OP_BUILD_SET,
    // instrukcje złożone (mniej skoków w pętli VM): arg = pola bitowe, patrz compiler.cpp
    OP_BIN_K, OP_CMP_K, OP_AUG_LOCAL, OP_FOR_LOCAL, OP_LOCAL_ATTR,
    OP_YIELD, OP_YIELD_FROM, OP_PICK, OP_REVERSE,
};

// Operatory dla OP_BIN / OP_CMP
enum BinOp : uint8_t { B_ADD, B_SUB, B_MUL, B_DIV, B_IDIV, B_MOD, B_POW, B_MATMUL, B_AND, B_OR, B_XOR, B_SHL, B_SHR };
enum CmpOp : uint8_t { C_LT, C_GT, C_LE, C_GE, C_EQ, C_NE, C_IN, C_NOT_IN, C_IS, C_IS_NOT };

inline uint32_t enc(Op op, uint32_t arg = 0) { return (uint32_t)op | (arg << 8); }
inline Op opOf(uint32_t w) { return (Op)(w & 0xFF); }
inline uint32_t argOf(uint32_t w) { return w >> 8; }

}  // namespace vx
