package fr.zeffut.mcphone.client.render;

/** Ajouté à l'état de rendu des joueurs : progression du téléphone sorti (0 = rangé, 1 = en main). */
public interface PhoneHolder {
    float mcphone$phone();

    void mcphone$setPhone(float value);

    boolean mcphone$own();

    void mcphone$setOwn(boolean value);
}
