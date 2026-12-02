# Contributing to Lava Note

## License of contributions

Lava Note is licensed under the [Apache License, Version 2.0](LICENSE).
By submitting a pull request, patch or other contribution, you agree that it
is licensed under the same license, as described in section 5 of the Apache
License. You keep the copyright on what you write.

Only submit work you wrote yourself or have the right to submit. If a change
includes code from another project, say so in the pull request and keep that
code's original copyright and license notices.

## File headers

Every source file (`.kt`, `.kts`, `.gradle`, `.py`, `.sh`, `.xml`) starts
with an SPDX header:

```kotlin
// SPDX-FileCopyrightText: 2026 The Lava Note Authors
// SPDX-License-Identifier: Apache-2.0
```

Python and shell scripts use `#` comments, after the shebang line. XML files
use `<!-- -->` comments, after the `<?xml ...?>` declaration.

To add missing headers, or to check that none are missing:

```sh
python3 tools/license_headers.py --fix
python3 tools/license_headers.py --check
```

## Authors

If this is your first substantial contribution, add yourself to
[AUTHORS](AUTHORS) in the same pull request.
