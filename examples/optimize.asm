bits 32
section .text
%include "copies.inc"

start:
    copy eax, eax  ; redundant for this call only
    copy ecx, ebx
    mov eax, 0
%ifdef FAST
    add ecx, 7     ; overwrites arithmetic flags
%else
    mov edx, ecx   ; preserves arithmetic flags
%endif
    ret
