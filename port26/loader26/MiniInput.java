package honoka.loader26;

// Кнопки холста и физические клавиши идут одним маршрутом независимо от порядка загрузки canvas.dll.
final class MiniInput {
    static boolean send(String id,String action){
        if(!id.equals("honoka_snake_lobby") && !id.equals("honoka_slova_lobby"))return false;
        Channels.send("minic",Channels.utf(id+" "+action));
        return true;
    }
    static boolean key(String id,int scan){
        String action=switch(scan){ // SDL3
            case 82,26 -> "up";
            case 81,22 -> "down";
            case 80,4 -> "left";
            case 79,7 -> "right";
            case 44 -> "toggle";
            default -> "";
        };
        if(id.equals("honoka_snake_lobby") && !action.isEmpty())return send(id,action);
        if(id.equals("honoka_slova_lobby") && (scan==40||scan==88||scan==42))
            return send(id,scan==42?"backspace":"enter");
        return false;
    }
    static void typed(String id,int cp){
        int c=Character.toUpperCase(cp);
        if(id.equals("honoka_slova_lobby") && (c=='Ё'||(c>='А' && c<='Я')))send(id,String.valueOf((char)c));
    }
}
