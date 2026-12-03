/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "api.h"
int counter = 5;
static int eng_add(int a, int b) { return a + b; }
static void eng_print(const char *s) { printf("engine prints for the game: %s\n", s); }
engfuncs_t engfuncs = { eng_add, eng_print, &counter };

/* The host passes the game's GetAPI as a table index (what dlsym would return). */
__attribute__((export_name("engine_start")))
int engine_start(int getapi) {
	gamefuncs_t g;
	memset(&g, 0, sizeof(g));
	char *buf = malloc(64);
	snprintf(buf, 64, "engine malloc'd %p", (void *)buf);
	puts(buf);
	((getapi_t)getapi)(&engfuncs, &g);
	int r = g.think(10);
	double s = g.scale(1.5);
	printf("think(10) = %d (expect 115), scale(1.5) = %.2f (expect 4.50), counter = %d (expect 6)\n", r, s, counter);
	fflush(stdout);
	return r;
}

/* Runs a game benchmark by table slot after GetAPI. */
__attribute__((export_name("engine_bench")))
int engine_bench(int getapi, int bench, int n) {
	gamefuncs_t g;
	((getapi_t)getapi)(&engfuncs, &g);
	return ((int (*)(int))bench)(n);
}
