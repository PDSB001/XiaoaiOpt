// Bridge from Dart's internal arm64 convention to a general-register-only C helper.
.text
.p2align 2
.global gesture_predicate
.hidden gesture_predicate
.type gesture_predicate, %function
gesture_predicate:
    bti c
    sub sp, sp, #176
    stp x0, x1, [sp, #0]
    stp x2, x3, [sp, #16]
    stp x4, x5, [sp, #32]
    stp x6, x7, [sp, #48]
    stp x8, x9, [sp, #64]
    stp x10, x11, [sp, #80]
    stp x12, x13, [sp, #96]
    stp x14, x15, [sp, #112]
    stp x16, x17, [sp, #128]
    stp x18, x30, [sp, #144]
    mrs x16, nzcv
    str x16, [sp, #160]
    ldp x0, x1, [x15]
    mov x2, x28
    mov x3, x27
    bl allow_voice_double_tap
    str w0, [sp, #168]
    ldr x16, [sp, #160]
    msr nzcv, x16
    ldp x0, x1, [sp, #0]
    ldp x2, x3, [sp, #16]
    ldp x4, x5, [sp, #32]
    ldp x6, x7, [sp, #48]
    ldp x8, x9, [sp, #64]
    ldp x10, x11, [sp, #80]
    ldp x12, x13, [sp, #96]
    ldp x14, x15, [sp, #112]
    ldp x18, x30, [sp, #144]
    ldr w16, [sp, #168]
    cbz w16, 1f
    ldp x16, x17, [sp, #128]
    add sp, sp, #176
    // Dart's canonical true is 0x20 bytes past the null object in x22.
    add x0, x22, #0x20
    ret
1:
    add sp, sp, #176
    adrp x16, original_predicate
    ldr x16, [x16, :lo12:original_predicate]
    br x16
.size gesture_predicate, .-gesture_predicate
.section .note.GNU-stack,"",%progbits
