package honoka.loader26;

import java.util.ArrayList;
import java.util.List;

/**
 * Перенос Ui.java 1.8.9 (docs/NAV-V2.md §7, docs/UI-V1.md §1) один в один: палитра, панели с пиксельной рамкой,
 * кнопки, значки 8×8, текст шрифтом Monocraft ({@link Mono}). Рисует через текущий {@link Gfx}.
 * Параметр fr (шрифт игры в 1.8.9) оставлен, чтобы код окон переносился построчно; не используется.
 */
final class Ui {
    static final int BG=0xEB1A1E28, SUB=0xFF232838, OUT=0xFF0B0D12, EDGE=0xFF3A4156, SHADE=0xFF141821;
    static final int SEL=0xFF4C6EF5, SEL_EDGE=0xFF6F8BFF, SEL_SHADE=0xFF3A56C8;
    static final int TEXT=0xFFFFFF, DIM=0x8A93A8, OFF=0x555C6E, ACCENT=0x9FB4FF;
    static final int LINE=9;

    /** Масштаб интерфейса — как у игры 1.8.9: max(1, round(h/300)). */
    static int scale(int h){return Math.max(1,Math.round(h/300f));}

    /** Масштаб окон: не крупнее, чем нужно, чтобы по высоте было не меньше 340 единиц (1080p → 3). */
    static int windowScale(int h){
        int sc=scale(h);
        while(sc>1 && h/sc<340)sc--;
        return sc;
    }

    // ---------- прямоугольники ----------
    static void rect(double x,double y,double w,double h,int argb){Gfx.cur.rect(x,y,w,h,argb);}
    static void flat(){}

    static void border(int x,int y,int w,int h,int t,int c){
        rect(x+1,y,w-2,t,c);
        rect(x+1,y+h-t,w-2,t,c);
        rect(x,y+1,t,h-2,c);
        rect(x+w-t,y+1,t,h-2,c);
    }
    static void panel(int x,int y,int w,int h){
        border(x,y,w,h,2,OUT);
        rect(x+2,y+2,w-4,h-4,BG);
        rect(x+2,y+2,w-4,1,EDGE);
        rect(x+2,y+3,1,h-5,EDGE);
        rect(x+3,y+h-3,w-5,1,0x80000000);
    }
    static void item(int x,int y,int w,int h,boolean selected){
        border(x,y,w,h,1,OUT);
        rect(x+1,y+1,w-2,h-2,selected?SEL:SUB);
        rect(x+1,y+1,w-2,1,selected?SEL_EDGE:EDGE);
        rect(x+1,y+2,1,h-3,selected?SEL_EDGE:EDGE);
        rect(x+2,y+h-2,w-3,1,selected?SEL_SHADE:SHADE);
    }
    static void bar(int x,int y,int w,int h,double frac,int argb){
        border(x,y,w,h,1,OUT);
        rect(x+1,y+1,w-2,h-2,0xFF10131A);
        int fw=(int)Math.round((w-2)*Math.max(0,Math.min(1,frac)));
        rect(x+1,y+1,fw,h-2,argb);
        rect(x+1,y+1,fw,1,0x50FFFFFF);
    }

    // ---------- значки 8×8 ----------
    static final String[] ICON_ROUTE={"##......","#####...","#######.","#####...","##......","#.......","#.......","#......."};
    static final String[] ICON_INFO={"...##...","...##...","........","..###...","...##...","...##...","...##...","..####.."};
    static final String[] ICON_WARP={"...#....","...##...","#######.","########","#######.","...##...","...#....","........"};
    static final String[] ICON_AUTO={"..####..",".#....#.","#..##..#","#.####.#","#.####.#","#..##..#",".#....#.","..####.."};
    static final String[] ICON_CLOSE={"##....##","###..###",".######.","..####..","..####..",".######.","###..###","##....##"};

    /** Пиксельный значок: '#' — пиксель цветом c (x, y — дробные, как glVertex2d после glScaled). */
    static void icon(String[] rows,double x,double y,int c){
        for(int r=0;r<rows.length;r++){
            String s=rows[r];
            int run=-1;
            for(int i=0;i<=s.length();i++){
                boolean on=i<s.length() && s.charAt(i)=='#';
                if(on && run<0)run=i;
                if(!on && run>=0){rect(x+run,y+r,i-run,1,c);run=-1;}
            }
        }
    }

    // ---------- текст ----------
    /** Строка шрифтом окон, без тени (непрозрачная). */
    static void text(Object fr,String s,double x,double y,int rgb){Mono.draw(Gfx.cur,s,x,y,0xFF000000|rgb);}
    /** Строка с прозрачностью (альфа меньше 4 — 4, как требовал шрифт 1.8.9). */
    static void textA(Object fr,String s,double x,double y,int argb){
        Mono.draw(Gfx.cur,s,x,y,(argb>>>24)<4?0x04000000|(argb&0xFFFFFF):argb);
    }
    static int width(Object fr,String s){return Mono.width(s);}

    /** Заголовок: КАПСОМ, разрядка +1. */
    static void header(Object fr,String s,double x,double y,int rgb){
        String u=s.toUpperCase(java.util.Locale.ROOT);
        for(int i=0;i<u.length();i++){
            String c=u.substring(i,i+1);
            text(fr,c,x,y,rgb);
            x+=width(fr,c)+1;
        }
    }
    static int headerWidth(Object fr,String s){
        String u=s.toUpperCase(java.util.Locale.ROOT);
        int w=0;
        for(int i=0;i<u.length();i++)w+=width(fr,u.substring(i,i+1))+1;
        return Math.max(0,w-1);
    }

    /** Перенос по словам под ширину maxW (длинное слово режется по буквам). */
    static List<String> wrap(Object fr,String s,int maxW){
        List<String> out=new ArrayList<>();
        for(String para:s.split("\n")){
            StringBuilder line=new StringBuilder();
            for(String word:para.split(" ")){
                if(word.isEmpty())continue;
                String cand=line.length()==0?word:line+" "+word;
                if(width(fr,cand)<=maxW){line.setLength(0);line.append(cand);continue;}
                if(line.length()>0)out.add(line.toString());
                line.setLength(0);
                while(width(fr,word)>maxW && word.length()>1){
                    int k=word.length()-1;
                    while(k>1 && width(fr,word.substring(0,k))>maxW)k--;
                    out.add(word.substring(0,k));
                    word=word.substring(k);
                }
                line.append(word);
            }
            if(line.length()>0 || para.isEmpty())out.add(line.toString());
        }
        return out;
    }

    // ---------- элементы окон ----------
    static final int B_NORMAL=0,B_PRIMARY=1,B_DANGER=2,B_OFF=3;
    static final int DANGER=0xFFC0392B,DANGER_EDGE=0xFFE05A4C,DANGER_SHADE=0xFF8E2A20;
    static final int HOVER=0xFF2C3346,HOVER_EDGE=0xFF4A5470;
    static final int WELL=0xFF12151D;
    static final int ROUTE=0xFFD060;

    static int style(String s){
        if("primary".equals(s))return B_PRIMARY;
        if("danger".equals(s))return B_DANGER;
        return B_NORMAL;
    }
    static void button(int x,int y,int w,int h,int st,boolean hover){
        int bg,edge,shade;
        if(st==B_PRIMARY){bg=hover?0xFF5C7CFF:SEL;edge=SEL_EDGE;shade=SEL_SHADE;}
        else if(st==B_DANGER){bg=hover?0xFFD44A3B:DANGER;edge=DANGER_EDGE;shade=DANGER_SHADE;}
        else if(st==B_OFF){bg=0xFF1C202B;edge=0xFF262B39;shade=0xFF161A22;}
        else{bg=hover?HOVER:SUB;edge=hover?HOVER_EDGE:EDGE;shade=SHADE;}
        border(x,y,w,h,1,OUT);
        rect(x+1,y+1,w-2,h-2,bg);
        rect(x+1,y+1,w-2,1,edge);
        rect(x+1,y+2,1,h-3,edge);
        rect(x+2,y+h-2,w-3,1,shade);
    }
    static int buttonText(int st){return st==B_OFF?OFF:st==B_NORMAL?0xD5DAE6:TEXT;}
    static void well(int x,int y,int w,int h){
        border(x,y,w,h,1,OUT);
        rect(x+1,y+1,w-2,h-2,WELL);
        rect(x+1,y+1,w-2,1,0xFF0D1016);
        rect(x+2,y+h-2,w-3,1,0xFF1B2029);
    }
    static void scrollbar(int x,int y,int w,int h,double off,double vis,double total,boolean hover){
        rect(x,y,w,h,0xFF0B0D12);
        if(total<=vis || total<=0)return;
        int th=Math.max(10,(int)Math.round(h*vis/total));
        int ty=y+(int)Math.round((h-th)*Math.max(0,Math.min(1,off/(total-vis))));
        rect(x,ty,w,th,hover?0xFF6F8BFF:0xFF4A5470);
        rect(x,ty,w,1,hover?0xFF9FB4FF:0xFF5E6A8A);
    }
    static void kv(Object fr,String k,String v,int x,int y,int w,int vc){
        text(fr,k,x,y,DIM);
        text(fr,v,x+w-width(fr,v),y,vc);
    }
    /** Вместить строку: сперва узкие пробелы (U+2009), не помогло — обрезать с «…». */
    static String fit(Object fr,String s,int maxW){
        if(s==null)return "";
        if(width(fr,s)-1<=maxW)return s;
        String t=s.replace(' ','\u2009');
        if(width(fr,t)-1<=maxW)return t;
        while(t.length()>0 && width(fr,t+"…")>maxW)t=t.substring(0,t.length()-1);
        return t+"…";
    }
    static final double SQUEEZE=0.7;
    /** Надпись, которая обязана влезть в maxW: узкие пробелы, буквы мельче (до 0.7), потом «…». */
    static void line(Object fr,String s,double x,double y,double w,double at,int maxW,int argb,int shadow){
        if(s==null || s.isEmpty() || maxW<=0)return;
        String t=width(fr,s)-1<=maxW?s:fit(fr,s.replace(' ','\u2009'),(int)Math.ceil(maxW/SQUEEZE));
        int tw=width(fr,t);
        if(tw-1<=maxW){
            double tx=x+(w-tw)*at;
            if(shadow!=0)textA(fr,t,tx+1,y+1,shadow);
            textA(fr,t,tx,y,argb);
            return;
        }
        double k=maxW/(double)(tw-1);
        Gfx.push();
        Gfx.translate(x+(w-tw*k)*at,y+3.5*(1-k));
        Gfx.scale(k);
        if(shadow!=0)textA(fr,t,1,1,shadow);
        textA(fr,t,0,0,argb);
        Gfx.pop();
    }
    static String fitHeader(Object fr,String s,int maxW){
        if(s==null)return "";
        if(headerWidth(fr,s)<=maxW)return s;
        String t=s;
        while(t.length()>0 && headerWidth(fr,t+"…")>maxW)t=t.substring(0,t.length()-1);
        return t+"…";
    }
    static int parseColor(String s,int def){
        if(s==null)return def;
        String t=s.startsWith("#")?s.substring(1):s;
        if(t.length()!=6)return def;
        try{return Integer.parseInt(t,16);}catch(NumberFormatException e){return def;}
    }

    // ---------- значки окон 8×8 ----------
    static final String[] ICON_SHIP={"...##...","..####..","..#..#..",".######.","########","##.##.##","#..##..#","...##..."};
    static final String[] ICON_STAR={"#..##..#",".#....#.","..####..","#.####.#","#.####.#","..####..",".#....#.","#..##..#"};
    static final String[] ICON_PLANET={"..####..",".#..###.","#.######","########","########","########",".######.","..####.."};
    static final String[] ICON_STATION={"...##...",".######.",".#....#.","###..###","###..###",".#....#.",".######.","...##..."};
    static final String[] ICON_POINT={"...##...","..####..",".##..##.","##....##","##....##",".##..##.","..####..","...##..."};
    static final String[] ICON_MODULE={".#.##.#.","########",".#....#.","##.##.##","##.##.##",".#....#.","########",".#.##.#."};
    static final String[] ICON_HANGAR={"...##...",".######.","########","#......#","#.####.#","#......#","#.####.#","#......#"};
    static final String[] ICON_SKILL={"...##...","..####..",".##..##.","##....##","...##...","..####..",".##..##.","##....##"};
    static final String[] ICON_SWORD={".......#","......##",".....##.","#...##..",".#.##...","..##....",".#.#....","#...#..."};
    static final String[] ICON_BLASTER={"........",".######.","########","#####...","##.#....","##......","##......","........"};
    static final String[] ICON_PICK={".#####..","#.....##","....##.#","...##..#","..##....",".##.....","##......","#......."};
    static final String[] ICON_LEAF={"....####","..######",".####.##",".###.###","###.####","##.####.",".#.###..","#......."};
    static final String[] ICON_HAMMER={"#####...","######..","#####...","...##...","....##..",".....##.","......##",".......#"};
    static final String[] ICON_HEART={".##..##.","########","########","########",".######.","..####..","...##...","........"};
    static final String[] ICON_FOOD={"....##..","...#..#.","..#....#",".#....#.","#.#..#..",".#.##...","#.#.....","##......"};
    static final String[] ICON_ARMOR={".##..##.","########","########",".######.",".######.",".######.","..####..","........"};
    static final String[] ICON_BUBBLE={"..####..",".#....#.","#..#...#","#.#....#","#......#","#......#",".#....#.","..####.."};

    static String[] iconByName(String n){
        if(n==null)return ICON_POINT;
        return switch(n){
            case "ship","pilot","piloting" -> ICON_SHIP;
            case "star","sun" -> ICON_STAR;
            case "planet" -> ICON_PLANET;
            case "station" -> ICON_STATION;
            case "module" -> ICON_MODULE;
            case "hangar" -> ICON_HANGAR;
            case "route" -> ICON_ROUTE;
            case "info" -> ICON_INFO;
            case "warp" -> ICON_WARP;
            case "auto" -> ICON_AUTO;
            case "close" -> ICON_CLOSE;
            case "skill","skills","endurance","navigation" -> ICON_SKILL;
            case "combat","melee","sword" -> ICON_SWORD;
            case "plasma","ship_weapons","weapon","blaster" -> ICON_BLASTER;
            case "mining","pick","pickaxe","hunting" -> ICON_PICK;
            case "gathering","gather","leaf" -> ICON_LEAF;
            case "craft","crafting","engineering","gunsmith","cooking","chemistry","hammer" -> ICON_HAMMER;
            case "heart" -> ICON_HEART;
            case "food" -> ICON_FOOD;
            case "armor" -> ICON_ARMOR;
            case "bubble","air" -> ICON_BUBBLE;
            default -> ICON_POINT;
        };
    }

    private Ui(){}
}
