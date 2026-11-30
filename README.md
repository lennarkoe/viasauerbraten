<p align="center">
  <img src="ViaSauerbraten.png" alt="Logo" width="150" />
</p>

# viasauerbraten


A Sauerbraten-to-Minecraft protocol bridge proxy.

## Disclaimer

This project is **100% vibe-coded**. I did absolutely nothing here.
This was all Claude AI. That evil, evil AI just wrote code and I couldn't stop it.

I just sat there, drank coffee, and occasionally typed "do something" into the keyboard.
The machine did the rest. Complain to Anthropic.

## What does this even do?

Lets you connect to a Sauerbraten server with a Minecraft client.
Yes, really. No, it wasn't my idea. Yes, it somehow works.

## Skins

`skins/sauerbraten/` contains the five Sauerbraten playermodels translated to
64×64 Minecraft skins, in grayscale plus red/blue/green team tints. The default
Sauerbraten skin (Mr. Fixit) is also available as `default_*.png`. A resource
pack with all skins is included, and the generator lives in `tools/skinforge/`.

The proxy applies the skins **directly, without a resource pack**: it ships
Mojang-signed texture data (`src/main/resources/skins/sauerbraten/textures.json`)
and sets it on the local player and the remote mannequins. Your own skin is
always the **blue** variant of your configured playermodel (default: Mr. Fixit).
Remote players are blue on your team and red on the enemy team in team modes;
green is only used in FFA.

See `skins/sauerbraten/README.md` and `NOTICE.md` for usage and credits.

## License

No clue. Ask the AI.
