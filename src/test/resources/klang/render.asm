; Win32 test driver for the pinned 992-tick stereo float fixture.
bits 32
global _start
%ifdef USE_SECTIONS
    %define RENDER __4klang_render@4
%else
    %define RENDER __4klang_render
%endif
extern RENDER
extern _GetStdHandle@4, _WriteFile@20, _ExitProcess@4
%define BUFFER_BYTES (992 * 6615 * 2 * 4)

section .bss
audio resb BUFFER_BYTES
written resd 1

section .text
_start:
    cld
    fninit
    push audio
    call RENDER
    push -11
    call _GetStdHandle@4
    push 0
    push written
    push BUFFER_BYTES
    push audio
    push eax
    call _WriteFile@20
    test eax, eax
    jz .failed
    cmp dword [written], BUFFER_BYTES
    jne .failed
    push 0
    call _ExitProcess@4
.failed:
    push 1
    call _ExitProcess@4
