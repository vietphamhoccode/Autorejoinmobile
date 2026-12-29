import unittest, json
from monitor import settings, locate, confirm, watch, scan, targets, edit_config
from unittest.mock import patch, Mock, mock_open
from pathlib import Path

class Tests(unittest.TestCase):
    def setUp(self):
        self.c=json.loads(Path("config.json").read_text())
        self.words=[("Disconnected",400,200,200,50),("Reconnect",540,410,120,40)]
    def test_public(self):
        self.assertEqual(settings(self.c)[0],"roblox://placeId=2753915549")
    def test_defaults(self):
        self.assertEqual(self.c['minutes'],60)
        self.assertEqual(targets(self.c),[])
    def test_pairs(self):
        link="https://www.roblox.com/share?code=a1&type=Server"
        c=edit_config(self.c,"1","net.one, net.two")
        c=edit_config(c,"3",link+",")
        self.assertEqual([(r[2],r[0]) for r in targets(c)],
                         [("net.one",link),("net.two","roblox://placeId=2753915549")])
        d=edit_config(c,"1","net.two,net.one,net.three")
        self.assertEqual(d["vip_link"],","+link+",")
        self.assertEqual(edit_config(d,"2","13")["minutes"],13)
        for choice,value in [("1","net.one,net.one"),("1","net.one,"),("3",link),("3",",,"),
                             ("3",link+",bad"),("2","0"),("2","-1")]:
            with self.assertRaises(ValueError): edit_config(c,choice,value)
    def test_clone(self):
        c=dict(self.c,package="net.example.Clone_03",backend="su")
        self.assertEqual(settings(c)[2],"net.example.Clone_03")
        self.assertEqual(settings(c)[-1],"su")
        for value in ["foo", "x.y;id", "x.y\n", "a..b", "a.b/Activity", "a.b $(id)", None]:
            with self.assertRaises(ValueError):
                settings(dict(c,package=value))
        with self.assertRaises(ValueError):
            settings(dict(c,backend="su -c"))
    def test_vip(self):
        for url in ["https://www.roblox.com/share?code=abc123&type=Server","https://www.roblox.com/games/2753915549/Test?privateServerLinkCode=00011"]:
            self.assertEqual(settings(dict(self.c,vip_link=url))[0],url)
    def test_invalid(self):
        for v in ["https://evil.com/share?code=x&type=Server","https://www.roblox.com/games/1?privateServerLinkCode=00011","https://www.roblox.com/share?code=x&type=Server';id","https://www.roblox.com/share?code=x&type=Experience"]:
            with self.assertRaises(ValueError): settings(dict(self.c,vip_link=v))
        for key,val in [('minutes',0),('auto_reconnect','false'),('package','foo'),('scan_seconds',True)]:
            with self.assertRaises(ValueError): settings(dict(self.c,**{key:val}))
    def test_detect(self):
        self.assertEqual(locate(self.words,1000,600),(600,430))
        self.assertIsNone(locate(self.words[1:],1000,600))
        self.assertIsNone(locate(self.words+[self.words[1]],1000,600))
        self.assertIsNone(locate(self.words,400,300))
        self.assertTrue(confirm((600,430),(602,430)))
        self.assertFalse(confirm((600,430),(630,450)))
    def test_background(self):
        with patch("autorejoin.ocr.subprocess.run") as ocr:
            self.assertIsNone(scan(lambda _:b"", "guard"))
            ocr.assert_not_called()
    def test_tap(self):
        shell=Mock(return_value=Mock(returncode=0,stdout=b"TAPPED"))
        with patch("autorejoin.ocr.scan",side_effect=[(600,430),(602,430)]), patch("autorejoin.ocr.subprocess.run",shell), patch("autorejoin.ocr.time.sleep",side_effect=[None,KeyboardInterrupt]), patch("builtins.open",mock_open()),patch("autorejoin.ocr.Path.exists",return_value=False):
            with self.assertRaises(KeyboardInterrupt):
                watch("net.example.Clone_03",12,45,["su","-c"])
        self.assertEqual(shell.call_count,1)
        command=shell.call_args.args[0][-1]
        self.assertIn("mCurrentFocus",command)
        self.assertIn(" net.example.Clone_03/",command)
        self.assertIn("input tap 602 430",command)
    def test_vn(self):
        row=lambda words,y:[(w,400+50*i,y,45,24) for i,w in enumerate(words.split())]
        self.assertIsNotNone(locate(row("Mất kết nối",200)+row("Kết nối lại",400),1000,600))
    def test_lobby_and_kick(self):
        from autorejoin.ocr import detect_lobby_or_kick
        self.assertEqual(detect_lobby_or_kick([("Home",50,550,60,25),("Charts",200,550,70,25)],1000,600),"lobby")
        self.assertEqual(detect_lobby_or_kick([("Trang",50,550,50,25),("chủ",110,550,40,25),("Hình",200,550,50,25),("đại",260,550,40,25),("diện",310,550,40,25)],1000,600),"lobby")
        self.assertEqual(detect_lobby_or_kick([("Disconnected",400,200,200,50),("Leave",540,410,100,40)],1000,600),"kick")
        self.assertIsNone(detect_lobby_or_kick(self.words,1000,600))
if __name__=="__main__": unittest.main()
