# Partial reader fixture scratch setup

The first setup command below ran from `/workspace/email` without a positional argument. Its empty directory value reached `git -C "" init -q` on the existing repository. The quiet Git command produced no output. The subsequent attempt to create `/legacy` was denied. The command exited 1. This command was not replayed.

```bash
partial_dir="$1"
mkdir -p "$partial_dir"
git -C "$partial_dir" init -q
path=legacy/ui/legacy/src/test/java/app/smallthings/email/legacy/ui/messageview/ReaderDelayedLoadingTest.kt
mkdir -p "$partial_dir/$(dirname "$path")" &&
git show "773117e:$path" > "$partial_dir/$path" &&
git -C "$partial_dir" add -- "$path" &&
printf '%s\n' "$partial_dir"
```

Tool receipt `2e20f4`, exit 1.

```text
mkdir: cannot create directory ‘’: No such file or directory
mkdir: cannot create directory ‘/legacy’: Permission denied
```

The corrected setup used the explicit absolute scratch directory `/workspace/verification/reader-plaintext-recovery.c6kIUeXG/partial`. Its receipt `d77e61` exited 0. The canonical checkout reported HEAD `773117e` and an empty `git status --short`. These observations establish tracked worktree cleanliness and the expected revision. Git configuration byte identity was not checked.
