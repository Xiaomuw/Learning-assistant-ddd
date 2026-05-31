"use client";

import { usePathname } from "next/navigation";

export default function AppShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const isAdmin = pathname.startsWith("/admin");

  if (isAdmin) {
    return (
      <div className="min-h-[100dvh] w-full bg-[#f8f3e7] text-neo-ink">
        {children}
      </div>
    );
  }

  return (
    <div className="mx-auto w-full max-w-md h-[100dvh] bg-neo-bg relative overflow-hidden flex flex-col md:border-x-4 md:border-black md:shadow-[16px_16px_0px_0px_#1e293b]">
      {children}
    </div>
  );
}

