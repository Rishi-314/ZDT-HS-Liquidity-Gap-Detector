# Methodology Note — PowerShell JSON Body Serialization

**Date:** 2026-10-07
**Stage:** Task A (Scale-up experiment)
**Status:** Resolved

## Problem

When building a 150,528-float input array for ResNet-50 inference
via PowerShell, every request returned HTTP 400 with the error:

    JSON parse error: Cannot deserialize value of type `float[]`
    from Object value (token `JsonToken.START_OBJECT`)

Jackson was reading `{` (object) where it expected `[` (array).

## Root cause

PowerShell's `ConvertTo-Json` cmdlet has a known behavior with
large arrays created via `New-Object float[] N`: it serializes the
array as a JSON **object with numeric keys**:

    {"0": 0, "1": 0, ..., "150527": 0}

instead of a JSON array:

    [0, 0, ..., 0]

This is documented behavior under PowerShell's default depth and
type inference rules. The result is valid JSON but has the wrong
shape for a `float[]` target.

A second, related issue: when passing a large string as an argument
to `Start-Job`, PowerShell serializes the argument across the job
boundary. Bodies larger than ~64 KB can be corrupted in transit,
leading to parse errors inside the worker. This manifested as
155,006 failed requests with 0 successes in the first attempt.

## Fix

Two changes:

**1. Build the JSON body manually.**

```powershell
$n = 150528
$sb = New-Object System.Text.StringBuilder
[void]$sb.Append('{"data":[')
for ($i = 0; $i -lt $n - 1; $i++) { [void]$sb.Append('0,') }
[void]$sb.Append('0],"shape":[1,3,224,224]}')
$body = $sb.ToString()