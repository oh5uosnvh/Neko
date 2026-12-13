#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <time.h>

#include "quickjs.h"

enum {
    SCRIPT_LIMIT = 256 * 1024,
    JSON_LIMIT = 2 * 1024 * 1024,
    HEAP_LIMIT = 32 * 1024 * 1024,
    STACK_LIMIT = 192 * 1024,
    // QuickJS polls at interpreter control-flow checkpoints and in its regex VM.
    // This caps polls, not individual bytecode instructions.
    POLL_LIMIT = 400,
};

typedef struct {
    int64_t deadline;
    unsigned polls;
    bool stopped;
} Budget;

static int64_t monotonic_ms(void) {
    struct timespec now;
    if (clock_gettime(CLOCK_MONOTONIC, &now) != 0) return INT64_MAX;
    return (int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

static int interrupt(JSRuntime *runtime, void *opaque) {
    (void)runtime;
    Budget *budget = opaque;
    budget->stopped = budget->stopped || ++budget->polls > POLL_LIMIT ||
        monotonic_ms() >= budget->deadline;
    return budget->stopped;
}

static JSContext *new_context(JSRuntime *runtime) {
    JSContext *ctx = JS_NewContextRaw(runtime);
    if (!ctx) return NULL;
    // Core language only. No host functions, module loader, typed arrays / Atomics,
    // promise job runner, or process/browser objects. BigInt comes with base objects.
    if (JS_AddIntrinsicBaseObjects(ctx) || JS_AddIntrinsicEval(ctx) || JS_AddIntrinsicRegExp(ctx) ||
        JS_AddIntrinsicJSON(ctx) || JS_AddIntrinsicMapSet(ctx)) {
        JS_FreeContext(ctx);
        return NULL;
    }
    return ctx;
}

static char *copy_bytes(JNIEnv *env, jbyteArray array, jsize length) {
    // QuickJS requires a trailing zero even when the explicit length is provided.
    char *bytes = malloc((size_t)length + 1);
    if (!bytes) return NULL;
    (*env)->GetByteArrayRegion(env, array, 0, length, (jbyte *)bytes);
    if ((*env)->ExceptionCheck(env)) {
        free(bytes);
        return NULL;
    }
    bytes[length] = '\0';
    return bytes;
}

JNIEXPORT jbyteArray JNICALL
Java_io_nekohasekai_sagernet_group_GroupYamlScriptNative_evaluate(
        JNIEnv *env, jclass type, jbyteArray script, jbyteArray input) {
    (void)type;
    jbyteArray output = NULL;
    jsize script_len = (*env)->GetArrayLength(env, script);
    jsize input_len = (*env)->GetArrayLength(env, input);
    if (script_len > SCRIPT_LIMIT || input_len > JSON_LIMIT) return NULL;

    char *source = copy_bytes(env, script, script_len);
    if (!source) return NULL;
    char *json = copy_bytes(env, input, input_len);
    JSRuntime *runtime = NULL;
    JSContext *ctx = NULL;
    JSValue init = JS_UNDEFINED, main = JS_UNDEFINED, arg = JS_UNDEFINED;
    JSValue result = JS_UNDEFINED, encoded = JS_UNDEFINED;
    const char *bytes = NULL;
    size_t size;
    int64_t start = monotonic_ms();
    if (!json || start == INT64_MAX) goto done;
    Budget budget = { .deadline = start + 1500 };
    runtime = JS_NewRuntime();
    if (!runtime) goto done;
    JS_SetMemoryLimit(runtime, HEAP_LIMIT);
    JS_SetMaxStackSize(runtime, STACK_LIMIT);
    JS_SetCanBlock(runtime, false);
    JS_SetInterruptHandler(runtime, interrupt, &budget);
    ctx = new_context(runtime);
    if (!ctx) goto done;
    init = JS_Eval(ctx, source, script_len, "conversion.js", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(init) || interrupt(runtime, &budget)) goto done;
    // Resolves both function declarations and lexical bindings such as const main.
    main = JS_Eval(ctx, "main", 4, "conversion.js", JS_EVAL_TYPE_GLOBAL);
    if (!JS_IsFunction(ctx, main)) goto done;
    arg = JS_ParseJSON(ctx, json, input_len, "input.json");
    if (JS_IsException(arg) || interrupt(runtime, &budget)) goto done;
    result = JS_Call(ctx, main, JS_UNDEFINED, 1, &arg);
    if (JS_IsException(result) || interrupt(runtime, &budget)) goto done;
    encoded = JS_JSONStringify(ctx, result, JS_UNDEFINED, JS_UNDEFINED);
    if (!JS_IsString(encoded) || interrupt(runtime, &budget)) goto done;
    bytes = JS_ToCStringLen(ctx, &size, encoded);
    if (!bytes || size > JSON_LIMIT || interrupt(runtime, &budget)) goto done;
    output = (*env)->NewByteArray(env, (jsize)size);
    if (output) (*env)->SetByteArrayRegion(env, output, 0, (jsize)size, (const jbyte *)bytes);

done:
    if (ctx) {
        JS_FreeCString(ctx, bytes);
        JS_FreeValue(ctx, encoded);
        JS_FreeValue(ctx, result);
        JS_FreeValue(ctx, arg);
        JS_FreeValue(ctx, main);
        JS_FreeValue(ctx, init);
        JS_FreeContext(ctx);
    }
    if (runtime) JS_FreeRuntime(runtime);
    free(json);
    free(source);
    // The pending JS exception is destroyed with its runtime. Never render or log it.
    return output;
}
