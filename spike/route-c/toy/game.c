/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 */
#include <stdio.h>
#include <stdlib.h>
#include "api.h"
static engfuncs_t *eng;
static int local = 100;
static int game_think(int x) {
	eng->print("think");
	(*eng->counter)++;            /* the engine's data, through its pointer */
	return eng->add(x, *eng->counter - 1) + local;
}
static double game_scale(double d) { return d * 3; }
static gamefuncs_t gf = { game_think, game_scale };   /* function pointers in data: relocated at load */
int GetAPI(engfuncs_t *e, gamefuncs_t *out) {
	eng = e;
	*out = gf;
	char *p = malloc(32);          /* the shared libc's malloc */
	printf("game GetAPI: malloc %p\n", (void *)p);
	return 1;
}

/* Microbenchmarks: n calls to the engine through its table (another module), to libc (a host
   import), and to a function pointer of our own (same module). */
static int own_add(int a, int b) { return a + b; }
static int (*volatile own_fp)(int, int) = own_add;
int bench_engine(int n) { int s = 0; for (int i = 0; i < n; i++) s = eng->add(s, i); return s; }
int bench_libc(int n) { int s = 0; for (int i = 0; i < n; i++) s += abs(i - n / 2); return s; }
int bench_own(int n) { int s = 0; for (int i = 0; i < n; i++) s = own_fp(s, i); return s; }
