package com.clarice.wakevoice;

import static com.clarice.wakevoice.VoiceOrder.labelKey;

/** The pointer is tied to a visible window. No automatic dwell clicks. */
final class VoicePointer {
    int x,y;
    private int width,height,window;
    private String owner="";
    private volatile boolean shown;
    boolean visible(){return shown;}
    void clear(){shown=false;}
    boolean matches(String pkg,int id,int w,int h){
        return shown&&owner.equals(pkg)&&window==id&&width==w&&height==h;
    }
    static String command(String raw,boolean active){
        String s=labelKey(raw).replaceFirst("^(?:agora |por favor )?","").replaceFirst(" por favor$","");
        if(s.matches("(?:(?:ativa|ative|ativar|ligue|liga|ligar|mostre|mostra|mostrar|abra|abre|abrir|quero|inicia|inicie|coloca|colocar) (?:o )?)?(?:modo )?(?:mouse|maus|cursor|ponteiro)(?: na tela| por voz)?"))return "center";
        if(s.matches("(?:desativar|desative|desativa|fechar|feche|fecha|some com|esconda|esconde|esconder|desligue|desliga|tira|tirar|ocultar|sair do) (?:o )?(?:modo )?(?:mouse|maus|cursor|ponteiro)"))return "off";
        boolean named=s.matches(".*\\b(?:mouse|maus|cursor|ponteiro)\\b.*");
        if(!active&&!named)return "";
        s=s.replaceFirst("^(?:mover |mova |move |leve |leva |arraste |arrasta )?(?:o )?(?:mouse|maus|cursor|ponteiro) ","")
           .replaceFirst(" (?:com )?(?:o )?(?:mouse|maus|cursor|ponteiro)$","");
        if(s.matches("centro|centraliza|centralize|(?:vai |volta |volte )?(?:pro |para o |ao |no )?(?:meio|centro)(?: da tela)?"))return "center";
        if(s.matches("(?:clique|clica|clicar|toque|toca|aperta|aperte|click)(?: ai| aqui| agora| nesse ponto| neste ponto| onde esta)?"))return "tap";
        s=s.replaceFirst("^(?:vai|va|anda|ande|mover|mova|move|leve|leva|mais|um pouco|um pouquinho) ","")
            .replaceFirst("^(?:mais |um pouco |um pouquinho )?","")
            .replaceFirst("^(?:pra |para |a )?(?:a )?","");
        if(s.matches("(?:cima|sobe|suba|subir|baixo|desce|desca|descer|esquerda|direita)(?: (?:mais|um pouco|um pouquinho|muito|bastante|um|uma|dois|duas|tres|quatro|cinco|[1-9])(?: vezes| passos?| pixels?)?)?")){
            String dir=s.split(" ")[0];
            String axis=dir.matches("cima|sobe|suba|subir")?"up":dir.matches("baixo|desce|desca|descer")?"down":dir.equals("esquerda")?"left":"right";
            String original=labelKey(raw);
            int steps=original.matches(".*\\b(?:pouquinho|pouco)\\b.*")?0:
                s.matches(".* (?:dois|duas).*")?2:s.contains(" tres")?3:s.contains(" quatro")?4:s.contains(" cinco")?5:
                s.matches(".* (?:muito|bastante)")?3:s.matches(".* [1-9].*")?Integer.parseInt(s.split(" ")[1]):1;
            return axis+steps;
        }
        return "";
    }
    boolean move(String command,String pkg,int id,int w,int h){
        if(command.equals("off")){clear();return true;}
        if(w<20||h<20||pkg.isEmpty())return false;
        if(command.equals("center")){
            owner=pkg;window=id;width=w;height=h;x=w/2;y=h/2;shown=true;
            return true;
        }
        if(!matches(pkg,id,w,h)){clear();return false;}
        if(!command.matches("(?:left|right|up|down)[0-9]"))return false;
        int n=command.charAt(command.length()-1)-'0';
        int unit=Math.min(w,h);
        int d=n==0?Math.max(3,unit/45):Math.max(8,unit/8)*n;
        if(command.startsWith("up"))y-=d;
        if(command.startsWith("down"))y+=d;
        if(command.startsWith("left"))x-=d;
        if(command.startsWith("right"))x+=d;
        x=Math.max(4,Math.min(w-5,x));y=Math.max(4,Math.min(h-5,y));
        return true;
    }
}
