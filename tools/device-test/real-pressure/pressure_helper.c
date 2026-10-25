#define _GNU_SOURCE
#include <errno.h>
#include <inttypes.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <sys/mman.h>

#ifdef PRESSURE_TEST_MODE
#define STEP_BYTES 64ULL
#define STEP_DELAY_NS 2000000ULL
#define DEADLINE_NS 60000000ULL
#define TOUCH_CHECK_PAGES 2
#else
#define STEP_BYTES (64ULL * 1024 * 1024)
#define STEP_DELAY_NS 2000000000ULL
#define DEADLINE_NS 60000000000ULL
#define TOUCH_CHECK_PAGES 256
#endif
#define MAX_STEPS 30
static volatile sig_atomic_t stopping;
static uint64_t minimum_available = UINT64_MAX;
static void on_signal(int sig) { (void)sig; stopping = 1; }
static uint64_t boot_ns(void) {
  struct timespec t;
#ifdef CLOCK_BOOTTIME
  if (clock_gettime(CLOCK_BOOTTIME, &t)) return 0;
#else
  if (clock_gettime(CLOCK_MONOTONIC, &t)) return 0;
#endif
  return (uint64_t)t.tv_sec * 1000000000ULL + t.tv_nsec;
}
static int valid_token(const char *s) {
  size_t n = strlen(s);
  if (!n || n > 64) return 0;
  for (; *s; ++s) if (!( (*s >= 'a' && *s <= 'z') || (*s >= 'A' && *s <= 'Z') ||
                         (*s >= '0' && *s <= '9') || *s == '_' || *s == '-')) return 0;
  return 1;
}
static int mem_available(uint64_t *bytes) {
#ifdef PRESSURE_TEST_MODE
  extern int test_mem_available(uint64_t *);
  return test_mem_available(bytes);
#else
  FILE *f = fopen("/proc/meminfo", "r"); char line[256]; uint64_t kb = 0; int found = 0;
  if (!f) return -1;
  while (fgets(line, sizeof(line), f))
    if (sscanf(line, "MemAvailable: %" SCNu64 " kB", &kb) == 1) { found = 1; break; }
  fclose(f);
  if (!found || kb > UINT64_MAX / 1024) return -1;
   *bytes = kb * 1024;
   if (*bytes < minimum_available) minimum_available = *bytes;
   return 0;
#endif
}
static int low_memory(uint64_t current, uint64_t initial) { return current < initial / 10; }
static int usable_initial_memory(int read_error, uint64_t available) { return !read_error && available != 0; }
static const char *stop_decision(uint64_t now, uint64_t deadline, uint64_t current,
                                uint64_t initial, int signal_seen, int mem_error) {
  if (signal_seen) return "signal";
  if (!now) return "clock_failed";
  if (now >= deadline) return "deadline";
  if (mem_error) return "meminfo_failed";
  if (low_memory(current, initial)) return "low_mem_available";
  return NULL;
}
static uint64_t start_ticks(void) {
  FILE *f = fopen("/proc/self/stat", "r"); char b[4096], *p, *save; unsigned field = 3; uint64_t value = 0;
  if (!f) return 0;
  if (!fgets(b, sizeof(b), f)) { fclose(f); return 0; }
  fclose(f);
  // comm (field 2) may contain spaces/parentheses; begin tokenizing after its final ')'.
  p = strrchr(b, ')'); if (!p || p[1] != ' ') return 0;
  p += 2;
  for (char *tok = strtok_r(p, " ", &save); tok; tok = strtok_r(NULL, " ", &save), ++field)
    if (field == 22) { char *end; errno = 0; value = strtoull(tok, &end, 10); return errno || end == tok ? 0 : value; }
  return 0;
}
static void event(const char *token, const char *type, uint64_t initial, uint64_t current,
                  int adj, unsigned step, uint64_t bytes, uint64_t released,
                  const char *reason, const char *state) {
  printf("{\"event\":\"%s\",\"boottimeNs\":%" PRIu64 ",\"token\":\"%s\",\"pid\":%ld,\"processStartTicks\":%" PRIu64 ",\"initialMemAvailableBytes\":%" PRIu64 ",\"memAvailableBytes\":%" PRIu64 ",\"minMemAvailableBytes\":%" PRIu64 ",\"oomScoreAdj\":%d,\"step\":%u,\"allocatedBytes\":%" PRIu64 ",\"mappingsReleasedBytes\":%" PRIu64 ",\"stopReason\":\"%s\",\"status\":\"%s\"}\n",
         type, boot_ns(), token, (long)getpid(), start_ticks(), initial, current, minimum_available, adj, step,
         bytes, released, reason, state);
  fflush(stdout);
}
#ifndef PRESSURE_TEST_MODE
static int set_and_check_adj(void) {
  FILE *f = fopen("/proc/self/oom_score_adj", "w"); int failed = !f;
  if (f) { if (fprintf(f, "1000\n") < 0) failed = 1; if (fclose(f)) failed = 1; }
  if (failed) return -1;
  f = fopen("/proc/self/oom_score_adj", "r"); int adj = -1;
  if (!f || fscanf(f, "%d", &adj) != 1 || adj != 1000) { if (f) fclose(f); return -1; }
  fclose(f); return adj;
}
#endif

#ifdef PRESSURE_TEST_MODE
static uint64_t fake_mem = 1000; static unsigned allocations; static int fake_adj_ok = 1, fake_mem_error;
int test_mem_available(uint64_t *v) { *v = fake_mem; return fake_mem_error ? -1 : 0; }
static int fake_set_adj(void) { return fake_adj_ok ? 1000 : -1; }
static void *fake_alloc(size_t size) { ++allocations; return malloc(size); }
static void fake_free(void *p) { free(p); }
static int run_decision_tests(void) {
  uint64_t v; if (mem_available(&v) || v != fake_mem || !low_memory(99,1000) || low_memory(100,1000)) return 1;
  fake_mem = 0;
  if (!mem_available(&v) && usable_initial_memory(0, v)) return 7;
  fake_mem = 1000; fake_mem_error = 1;
  int mem_error = mem_available(&v) != 0;
  if (usable_initial_memory(mem_error, v) || strcmp(stop_decision(1,20,1000,1000,0,mem_error), "meminfo_failed")) return 8;
  fake_mem_error = 0;
  const char *decision = stop_decision(10,20,99,1000,0,0);
  if (!decision || strcmp(decision, "low_mem_available")) return 2;
  if (strcmp(stop_decision(20,20,1000,1000,0,0), "deadline")) return 3;
  signal(SIGTERM, on_signal); raise(SIGTERM);
  decision = stop_decision(10,20,1000,1000,stopping,0);
  if (!decision || strcmp(decision, "signal")) return 4;
  stopping = 0;
  fake_adj_ok = 0;
  if (fake_set_adj() != -1 || allocations != 0) return 5;
  fake_adj_ok = 1;
  void *p = fake_alloc((size_t)STEP_BYTES); if (!p || allocations != 1) return 6;
  fake_free(p); puts("decision tests passed (64-byte fake allocations)"); return 0;
}
#endif

int main(int argc, char **argv) {
#ifdef PRESSURE_TEST_MODE
  if (argc == 2 && !strcmp(argv[1], "--decision-tests")) return run_decision_tests();
  fprintf(stderr, "test-only binary: use --decision-tests\n"); return 2;
#endif
  if (argc != 3 || strcmp(argv[1], "--token") || !valid_token(argv[2])) {
    fprintf(stderr, "usage: pressure_helper --token SAFE_TOKEN\n"); return 2;
  }
  const char *token = argv[2];
#ifndef __ANDROID__
  (void)event; (void)token;
  fprintf(stderr, "refusing pressure allocation on non-Android\n"); return 3;
#else
  int adj = set_and_check_adj(); uint64_t initial = 0, current = 0;
  if (adj != 1000) { event(token,"end",0,0,adj,0,0,0,"oom_adj_failed","refused"); return 4; }
  int initial_mem_error = mem_available(&initial) != 0;
  if (!usable_initial_memory(initial_mem_error, initial)) { event(token,"end",initial,initial,adj,0,0,0,"meminfo_failed","error"); return 5; }
  long page_size = sysconf(_SC_PAGESIZE);
  if (page_size <= 0) { event(token,"end",initial,initial,adj,0,0,0,"page_size_failed","error"); return 6; }
  signal(SIGTERM, on_signal); signal(SIGINT, on_signal);
  const uint64_t start = boot_ns(), deadline = start + DEADLINE_NS;
  if (!start || !start_ticks()) { event(token,"end",initial,initial,adj,0,0,0,"identity_or_clock_failed","refused"); return 6; }
  uint64_t allocated = 0, released = 0; unsigned step = 0;
  void *maps[MAX_STEPS] = {0}; const char *reason = "max_steps";
  event(token,"start",initial,initial,adj,0,0,0,"running","running");
  while (step < MAX_STEPS) {
    uint64_t wait_until = boot_ns() + STEP_DELAY_NS;
    int abort_wait = 0;
    while (!stopping) {
      uint64_t now = boot_ns();
      int error = mem_available(&current) != 0;
      const char *waiting = stop_decision(now, deadline, current, initial, stopping, error);
      if (waiting) { reason = waiting; abort_wait = 1; break; }
      if (now >= wait_until) break;
      usleep(100000);
    }
    if (abort_wait) break;
    int memerr = mem_available(&current) != 0;
    const char *decision = stop_decision(boot_ns(), deadline, current, initial, stopping, memerr);
    if (decision) { reason = decision; break; }
    void *p = mmap(NULL, STEP_BYTES, PROT_READ|PROT_WRITE, MAP_PRIVATE|MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) { reason = "allocation_failed"; break; }
    allocated += STEP_BYTES;
    int abort_step = 0;
    for (size_t off = 0, page = 0; off < STEP_BYTES; off += (size_t)page_size, ++page) {
      if (page % TOUCH_CHECK_PAGES == 0) {
        memerr = mem_available(&current) != 0;
        decision = stop_decision(boot_ns(), deadline, current, initial, stopping, memerr);
        if (decision) { reason = decision; abort_step = 1; break; }
      }
      ((volatile unsigned char *)p)[off] = (unsigned char)(step + 1);
    }
    if (abort_step) { if (munmap(p, STEP_BYTES) == 0) released += STEP_BYTES; break; }
    maps[step] = p; ++step;
    if (mem_available(&current)) { reason = "meminfo_failed"; break; }
    event(token,"step",initial,current,adj,step,allocated,released,"running","running");
  }
  if (step == MAX_STEPS) reason = "max_steps";
  for (unsigned i=0; i<step; ++i) if (maps[i] && munmap(maps[i], STEP_BYTES) == 0) released += STEP_BYTES;
  if (stopping) reason = "signal";
  if (mem_available(&current)) current = 0;
  event(token,"end",initial,current,adj,step,allocated,released,reason,
        released == allocated ? (stopping ? "terminated" : "complete") : "cleanup_error");
  return released == allocated ? 0 : 7;
#endif
}
