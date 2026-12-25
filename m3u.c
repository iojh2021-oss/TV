#include <jni.h>
#include <stdlib.h>
#include <string.h>
#define MAX 5000

/* Returns 6 ints per channel: name, url, group as (offset, length). HTTPS only. */
JNIEXPORT jintArray JNICALL
Java_io_github_iojh2021_tvguide_MainActivity_parse(JNIEnv *e, jclass c, jbyteArray data) {
    (void)c;
    jsize n = (*e)->GetArrayLength(e, data);
    char *b = malloc((size_t)n + 1);
    jint *out = malloc(sizeof(jint) * MAX * 6);
    if (!b || !out) { free(b); free(out); return NULL; }
    (*e)->GetByteArrayRegion(e, data, 0, n, (jbyte *)b);
    b[n] = 0;

    int count = 0, name = 0, nlen = 0, grp = 0, glen = 0;
    for (int i = 0; i < n && count < MAX;) {
        int end = i;
        while (end < n && b[end] != '\n') end++;
        int len = end - i;
        if (len && b[i + len - 1] == '\r') len--;
        char *s = b + i;
        if (len > 7 && !memcmp(s, "#EXTINF", 7)) {
            int quoted = 0;
            name = nlen = grp = glen = 0;
            for (int k = 7; k < len; k++) {
                if (!quoted && k + 13 < len && !memcmp(s + k, "group-title=\"", 13)) {
                    int q = k + 13;
                    while (q < len && s[q] != '"') q++;
                    grp = i + k + 13;
                    glen = q - k - 13;
                }
                if (s[k] == '"') quoted = !quoted;
                else if (s[k] == ',' && !quoted) {
                    name = i + k + 1;
                    nlen = len - k - 1;
                    break;
                }
            }
        } else if (len > 8 && !memcmp(s, "https://", 8)) {
            jint *r = out + 6 * count++;
            r[0] = name; r[1] = nlen; r[2] = i; r[3] = len; r[4] = grp; r[5] = glen;
            name = nlen = grp = glen = 0;
        }
        i = end + 1;
    }
    jintArray result = (*e)->NewIntArray(e, count * 6);
    if (result) (*e)->SetIntArrayRegion(e, result, 0, count * 6, out);
    free(b);
    free(out);
    return result;
}
