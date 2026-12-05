# Foldable layouts

Mail selects its layout from the current app window. There is no manual split-screen
setting. A saved mode from an older backup is preserved for compatibility; it does not
control the current layout.

On a foldable emulator or device, check the following using a synthetic mailbox:

- Open a message on the outer display, unfold, then fold again. Check that the same
  message stays selected and that Back returns to the same list and scroll position.
- Drag the pane dividers, enter a compact window, then widen it. Dividers must not
  take space or receive focus in compact mode; the wider view should remember the
  chosen widths subject to its current bounds.
- Resize in multi-window and rotate while folded and half-open. Check the *app*
  window, not the physical display. On a device with an occluding hinge, check
  readability and access to actions on both sides; a width-based split alone does
  not guarantee hinge avoidance.
