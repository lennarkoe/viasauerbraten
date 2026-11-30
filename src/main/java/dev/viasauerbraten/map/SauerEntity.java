package dev.viasauerbraten.map;

/**
 * Raw static map entity as stored in the OGZ ({@code struct entity}, shared/ents.h), after
 * {@code fixent()} version fix-ups. {@code index} is the position in the map's entity list, i.e.
 * the id the server uses for N_ITEMSPAWN / N_ITEMPICKUP etc.
 */
public record SauerEntity(int index, int type, float x, float y, float z,
                          int attr1, int attr2, int attr3, int attr4, int attr5, int reserved) {

    public int attr(int i) {
        return switch (i) {
            case 1 -> attr1;
            case 2 -> attr2;
            case 3 -> attr3;
            case 4 -> attr4;
            case 5 -> attr5;
            default -> throw new IllegalArgumentException("attr" + i);
        };
    }
}
