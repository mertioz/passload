// Dolphin recognizes an ELF executable even if scripts open in a text editor.
// The executable also contains a Python zip application appended by build.py.
#include <limits.h>
#include <stdio.h>
#include <unistd.h>

int main(void) {
    char path[PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", path, sizeof path);
    if (n <= 0 || (size_t)n >= sizeof path) return 1;
    path[n] = '\0';
    execl("/usr/bin/python3", "python3", "-IB", path, (char *)NULL);
    perror("Passload");
    return 1;
}
