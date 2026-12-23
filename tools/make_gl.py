#!/usr/bin/env python3
# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
"""Writes the part of framework/native/gl.c that every OpenGL ES function needs.

  make_gl.py <include folder of the NDK> > gl_all.h

For each function: a pointer to the one of Windows, which has the calling
convention of Windows, and an exported function that calls it.
"""
import re
import sys

HEADERS = ['GLES/gl.h', 'GLES/glext.h', 'GLES3/gl32.h', 'GLES2/gl2ext.h']
# gl.c has its own.
OWN = {'glGetString', 'glDebugMessageCallback', 'glDebugMessageCallbackKHR', 'glEGLImageTargetTexture2DOES',
       'glEGLImageTargetRenderbufferStorageOES', 'glEGLImageTargetTexStorageEXT', 'glEGLImageTargetTextureStorageEXT',
       'glFramebufferTexture2D', 'glTexSubImage2D', 'glTexImage2D', 'glClientWaitSync',
       'glGetIntegerv', 'glGetStringi', 'glCompressedTexImage2D', 'glCompressedTexSubImage2D',
       'glDrawArrays', 'glDrawElements', 'glDeleteTextures', 'glCopyTexImage2D', 'glCopyTexSubImage2D'}


def main():
    found = {}
    for header in HEADERS:
        text = open(f'{sys.argv[1]}/{header}', encoding='utf-8').read()
        text = re.sub(r'/\*.*?\*/', '', text, flags=re.S)
        for m in re.finditer(r'GL_API(?:CALL)?\s+([\w\s*]+?)\s*GL_APIENTRY\s+(gl\w+)\s*\(([^;]*?)\)\s*;', text, re.S):
            result, name, parameters = (' '.join(x.split()) for x in m.groups())
            found.setdefault(name, (result, parameters))
    if len(found) < 700:
        sys.exit(f'only {len(found)} functions')
    names = sorted(found)
    print('// Written by tools/make_gl.py.\nstatic struct {')
    for name in names:
        result, parameters = found[name]
        print(f'  {result} (HOST *{name})({parameters});')
    print('} host;')
    for name in names:
        if name in OWN:
            continue
        result, parameters = found[name]
        words = [] if parameters in ('', 'void') else parameters.split(',')
        values = ', '.join(re.search(r'(\w+)\s*(?:\[\d*\])?$', w.strip()).group(1) for w in words)
        back = '' if result == 'void' else 'return '
        print(f'EXPORT {result} {name}({parameters}) {{ {back}host.{name}({values}); }}')
    for name in sorted(OWN):
        if name in found:
            print(f'EXPORT {found[name][0]} {name}({found[name][1]});')
        else:
            sys.exit(f'no {name}')
    print('static const struct { const char* name; void* ours; } kFunctions[] = {')
    for name in names:
        print(f'  {{"{name}", (void*){name}}},')
    print('};')


main()
