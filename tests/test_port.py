import unittest
from scripts.prepare_port import convert

class PortTests(unittest.TestCase):
    def test_original_options_preserved(self):
        src=r'''@echo off
"%BIN%winws.exe" --wf-tcp=80,443,%GameFilterTCP% --wf-udp=443,19294-19344,%GameFilterUDP% ^
--filter-tcp=443 --hostlist="%LISTS%list-google.txt" --dpi-desync=multisplit --dpi-desync-split-pos=1 --dpi-desync-split-seqovl-pattern="%BIN%fake.bin" --new ^
--filter-udp=443 --dpi-desync=fake --new ^
--filter-tcp=%GameFilterTCP% --dpi-desync=multisplit
'''
        args,tcp,udp=convert(src,{'lists/list-google.txt','bin/fake.bin'})
        self.assertIn('--dpi-desync=multisplit',args)
        self.assertIn('--dpi-desync-split-seqovl-pattern=@bin/fake.bin',args)
        self.assertEqual(args.count('--new'),1)
        self.assertEqual(tcp,['80','443'])
        self.assertEqual(udp,['443','19294-19344'])
        self.assertFalse(any('%' in x for x in args))
    def test_unknown_windows_option_rejected(self):
        with self.assertRaises(ValueError):
            convert('"%BIN%winws.exe" --wf-raw=bad --filter-tcp=443 --dpi-desync=fake',set())

if __name__=='__main__': unittest.main()
