/* defs.h -- shared definitions for the include test */
#define VERSION 2

enum Mode { FAST, SLOW };

struct Item {
    int id;
    int value;
};