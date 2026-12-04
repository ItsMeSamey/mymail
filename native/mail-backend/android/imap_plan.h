#ifndef MAIL_BACKEND_IMAP_PLAN_H
#define MAIL_BACKEND_IMAP_PLAN_H
#include <stddef.h>
#include <stdint.h>

enum mail_plan_status {
    MAIL_PLAN_OK = 0,
    MAIL_PLAN_EMPTY = 1,
    MAIL_PLAN_NO_GROUPS = 2,
    MAIL_PLAN_TOO_LONG = 3,
    MAIL_PLAN_OUT_OF_MEMORY = 4
};

int32_t mail_imap_plan_v1(int64_t *ids, size_t count, int64_t budget, void *context,
                          void (*receive)(void *context, const uint8_t *ascii_z));
#endif
