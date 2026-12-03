/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 */
/* The toy's engine/game interface: tables of function pointers both ways, as hlsdk's
   enginefuncs_t / DLL_FUNCTIONS, and pointers into the engine's data. */
typedef struct { int (*add)(int, int); void (*print)(const char *); int *counter; } engfuncs_t;
typedef struct { int (*think)(int); double (*scale)(double); } gamefuncs_t;
typedef int (*getapi_t)(engfuncs_t *, gamefuncs_t *);
