# Contributing to Parda

Thanks for having a look. Bug reports, ideas and code are all welcome.

## Found a problem?

Check [When something doesn't work](../docs/troubleshooting.md) first. If it isn't there, [open an issue](https://github.com/pragunbhatt/parda/issues/new/choose). The most useful reports say which TV it is, what kind of file it was, and what you pressed.

For a security problem, please follow [SECURITY.md](SECURITY.md) instead.

## Have an idea?

Open an issue before you write a lot of code, so nobody builds something that doesn't fit. Parda tries to stay small. It plays your own films on your own TV at home, and a person who has never seen it should be able to use it without help.

## Changing the code

1. [Building Parda](../docs/building.md) explains how to build and test both apps.
2. [How Parda works](../docs/how-it-works.md) shows where everything is.
3. Make a branch, keep the change to one thing, and run `test/all.sh`.
4. If it changes something on the TV, try it with a real remote. An emulator hides most problems with focus, memory and speed.
5. Open a pull request and say what you tried it on.

A few habits of this code:

- The server has no npm packages. Please keep it that way.
- Lines stay under 120 characters.
- Comments say why, not what.
- Words on screen are short and plain. Say what happened and what to do next.
- TVs are slow computers. Anything that moves should stay smooth on a cheap one.

By contributing you agree that your work is shared under the [GNU GPL, version 3](../LICENSE), like the rest of Parda.
