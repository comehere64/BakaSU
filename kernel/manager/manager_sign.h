#ifndef MANAGER_SIGN_H
#define MANAGER_SIGN_H

// tiann/KernelSU
#define EXPECTED_SIZE_OFFICIAL 0x033b
#define EXPECTED_HASH_OFFICIAL "c371061b19d8c7d7d6133c6a9bafe198fa944e50c1b31c9d8daa8d7f1fc2d2d6"

// Baka-SU/BakaSU
#define EXPECTED_SIZE_BAKASU 0x3ad
#define EXPECTED_HASH_BAKASU "66a84a489ad9242bd2c5e6b767e319db37d44f9d448c1399f518d8bd0fc6e6bf"

// KOWX712/KernelSU
#define EXPECTED_SIZE_KOWX712 0x375
#define EXPECTED_HASH_KOWX712 "484fcba6e6c43b1fb09700633bf2fb4758f13cb0b2f4457b80d075084b26c588"

// Joker（本机管理器签名，内置常驻）
#define EXPECTED_SIZE_JOKER 0x3ad
#define EXPECTED_HASH_JOKER "66a84a489ad9242bd2c5e6b767e319db37d44f9d448c1399f518d8bd0fc6e6bf"

typedef struct {
    unsigned size;
    const char *sha256;
} apk_sign_key_t;

#endif /* MANAGER_SIGN_H */
